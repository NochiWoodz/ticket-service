package cl.duoc.tickets.mensajeria;

import cl.duoc.tickets.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Consumidor (Java) de la cola 1. Se ejecuta bajo demanda desde un endpoint REST:
 * toma mensajes con ACK MANUAL, los guarda en Oracle Cloud y solo entonces confirma (basicAck).
 * Si el mensaje es invalido o la BD falla, lo publica en la cola 2 con el motivo y lo confirma,
 * de modo que ningun mensaje se pierde ni se reprocesa en bucle.
 */
@Service
public class ColaConsumidorService {

    private static final Logger log = LoggerFactory.getLogger(ColaConsumidorService.class);

    private final RabbitTemplate rabbit;
    private final RabbitAdmin admin;
    private final MensajeColaStore store;
    private final ObjectMapper mapper;
    private final AppProperties.Rabbit cfg;

    public ColaConsumidorService(RabbitTemplate rabbit, RabbitAdmin admin, MensajeColaStore store,
                                 ObjectMapper mapper, AppProperties props) {
        this.rabbit = rabbit;
        this.admin = admin;
        this.store = store;
        this.mapper = mapper;
        this.cfg = props.rabbit();
    }

    public Map<String, Object> consumir(int max) {
        int limite = Math.max(1, Math.min(max, 100));
        List<Map<String, Object>> guardados = new ArrayList<>();
        List<Map<String, Object>> errores = new ArrayList<>();

        rabbit.execute(channel -> {
            for (int i = 0; i < limite; i++) {
                GetResponse r = channel.basicGet(cfg.cola1(), false);   // ack manual
                if (r == null) break;
                long tag = r.getEnvelope().getDeliveryTag();
                String cuerpo = new String(r.getBody(), StandardCharsets.UTF_8);
                TicketMensaje m = null;
                try {
                    m = mapper.readValue(cuerpo, TicketMensaje.class);
                    validar(m);
                    store.guardar(m);
                    guardados.add(resumen(m, "GUARDADO en " + store.destino()));
                } catch (DuplicateKeyException dup) {
                    guardados.add(resumen(m, "YA EXISTIA (consumo idempotente)"));
                } catch (Exception e) {
                    String motivo = e.getClass().getSimpleName() + ": " + e.getMessage();
                    publicarEnCola2(channel, cuerpo, m, motivo);
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("mensajeId", m != null ? m.mensajeId() : null);
                    err.put("motivo", motivo);
                    err.put("destino", cfg.cola2());
                    errores.add(err);
                    log.warn("Mensaje derivado a {}: {}", cfg.cola2(), motivo);
                }
                channel.basicAck(tag, false);
            }
            return null;
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("colaOrigen", cfg.cola1());
        out.put("destinoBD", store.destino());
        out.put("procesados", guardados.size() + errores.size());
        out.put("guardados", guardados);
        out.put("enviadosACola2", errores);
        out.put("estadoColas", estado());
        return out;
    }

    /** Lee (sin eliminar) los mensajes de la cola 2: basicGet sin ack y luego nack con requeue. */
    public Map<String, Object> verErrores(int max) {
        int limite = Math.max(1, Math.min(max, 100));
        List<Object> mensajes = new ArrayList<>();
        rabbit.execute(channel -> {
            List<Long> tags = new ArrayList<>();
            for (int i = 0; i < limite; i++) {
                GetResponse r = channel.basicGet(cfg.cola2(), false);
                if (r == null) break;
                tags.add(r.getEnvelope().getDeliveryTag());
                String cuerpo = new String(r.getBody(), StandardCharsets.UTF_8);
                try {
                    mensajes.add(mapper.readValue(cuerpo, Map.class));
                } catch (Exception e) {
                    mensajes.add(Map.of("cuerpoCrudo", cuerpo));
                }
            }
            for (Long t : tags) channel.basicNack(t, false, true);   // devolverlos a la cola 2
            return null;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cola", cfg.cola2());
        out.put("mostrados", mensajes.size());
        out.put("mensajes", mensajes);
        return out;
    }

    /** Publica en la cola 1 un mensaje invalido (sin codigo de ticket) para demostrar el manejo de errores del consumidor. */
    public Map<String, Object> enviarMensajeInvalido() {
        TicketMensaje invalido = new TicketMensaje(UUID.randomUUID().toString(), "GENERADO", null, null,
                "evento123", "usuarioX", null, null, null, null, null, LocalDateTime.now(), null);
        rabbit.convertAndSend(cfg.exchange(), cfg.routingKey(), invalido);
        return Map.of("enviadoA", cfg.cola1(), "mensajeId", invalido.mensajeId(),
                "nota", "Mensaje sin ticketCodigo: al consumir la cola 1 sera derivado a la cola 2");
    }

    public Map<String, Object> estado() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cola1", info(cfg.cola1()));
        m.put("cola2", info(cfg.cola2()));
        return m;
    }

    private Map<String, Object> info(String cola) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nombre", cola);
        QueueInformation qi = admin.getQueueInfo(cola);
        m.put("mensajes", qi != null ? qi.getMessageCount() : null);
        m.put("consumidores", qi != null ? qi.getConsumerCount() : null);
        return m;
    }

    private void validar(TicketMensaje m) {
        if (m.mensajeId() == null || m.ticketCodigo() == null || m.operacion() == null) {
            throw new IllegalArgumentException("Mensaje incompleto: mensajeId, ticketCodigo y operacion son obligatorios");
        }
    }

    private void publicarEnCola2(Channel ch, String cuerpo, TicketMensaje m, String motivo) throws java.io.IOException {
        byte[] body;
        if (m != null) {
            body = mapper.writeValueAsBytes(m.conError(motivo));
        } else {
            body = cuerpo.getBytes(StandardCharsets.UTF_8);
        }
        AMQP.BasicProperties props = new AMQP.BasicProperties.Builder()
                .contentType("application/json").deliveryMode(2)
                .headers(Map.of("x-error", motivo.length() > 250 ? motivo.substring(0, 250) : motivo))
                .build();
        ch.basicPublish("", cfg.cola2(), props, body);
    }

    private Map<String, Object> resumen(TicketMensaje m, String resultado) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("mensajeId", m.mensajeId());
        r.put("operacion", m.operacion());
        r.put("ticketCodigo", m.ticketCodigo());
        r.put("resultado", resultado);
        return r;
    }
}
