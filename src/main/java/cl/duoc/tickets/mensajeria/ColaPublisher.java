package cl.duoc.tickets.mensajeria;

import cl.duoc.tickets.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Productor (Java) que transmite mensajes a las DOS colas:
 *   1) Intenta publicar en la cola 1 (via tickets.exchange) y espera la confirmacion del broker
 *      (publisher confirm) y que el mensaje no sea devuelto por no ser enrutable (mandatory/returns).
 *   2) Si el envio falla por cualquier motivo, publica el ticket en la cola 2 (errores) con el motivo.
 */
@Component
public class ColaPublisher {

    private static final Logger log = LoggerFactory.getLogger(ColaPublisher.class);
    /** Routing key sin binding: se usa para demostrar un fallo real de enrutamiento hacia la cola 1. */
    public static final String RUTA_INEXISTENTE = "tickets.ruta-inexistente";

    private final RabbitTemplate rabbit;
    private final AppProperties.Rabbit cfg;

    public ColaPublisher(RabbitTemplate rabbit, AppProperties props) {
        this.rabbit = rabbit;
        this.cfg = props.rabbit();
    }

    public record ResultadoEnvio(String cola, String mensajeId, String motivo) {
        public String header() { return cola + (motivo != null ? " (" + motivo + ")" : ""); }
    }

    public ResultadoEnvio publicar(TicketMensaje m, boolean simularFallo) {
        if (!cfg.enabled()) {
            return new ResultadoEnvio("DESHABILITADA", m.mensajeId(), "RabbitMQ deshabilitado");
        }
        String routingKey = simularFallo ? RUTA_INEXISTENTE : cfg.routingKey();
        String motivo;
        try {
            CorrelationData cd = new CorrelationData(m.mensajeId());
            rabbit.convertAndSend(cfg.exchange(), routingKey, m, msg -> {
                msg.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                msg.getMessageProperties().setMessageId(m.mensajeId());
                return msg;
            }, cd);
            CorrelationData.Confirm confirm = cd.getFuture().get(cfg.confirmTimeoutMs(), TimeUnit.MILLISECONDS);
            if (cd.getReturned() != null) {
                motivo = "Mensaje no enrutable a la cola 1: " + cd.getReturned().getReplyText();
            } else if (!confirm.isAck()) {
                motivo = "El broker rechazo el mensaje (nack): " + confirm.getReason();
            } else {
                log.info("Ticket {} ({}) enviado a {}", m.ticketCodigo(), m.operacion(), cfg.cola1());
                return new ResultadoEnvio("COLA1", m.mensajeId(), null);
            }
        } catch (Exception e) {
            motivo = "Error enviando a la cola 1: " + e.getClass().getSimpleName() + " - " + e.getMessage();
        }
        log.warn("Fallo el envio del ticket {} a la cola 1 -> se deriva a la cola 2. Motivo: {}", m.ticketCodigo(), motivo);
        return enviarACola2(m, motivo);
    }

    public ResultadoEnvio enviarACola2(TicketMensaje m, String motivo) {
        try {
            rabbit.convertAndSend("", cfg.cola2(), m.conError(motivo), msg -> {
                msg.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                msg.getMessageProperties().setMessageId(m.mensajeId());
                msg.getMessageProperties().setHeader("x-error", motivo);
                return msg;
            });
            return new ResultadoEnvio("COLA2", m.mensajeId(), motivo);
        } catch (Exception e) {
            log.error("No se pudo enviar el ticket {} ni a la cola 2: {}", m.ticketCodigo(), e.getMessage());
            return new ResultadoEnvio("NINGUNA", m.mensajeId(), motivo + " | cola 2: " + e.getMessage());
        }
    }
}
