package cl.duoc.tickets.mensajeria;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Mensaje que viaja por RabbitMQ cada vez que el sistema de tickets crea, modifica o elimina un ticket.
 * Se serializa como JSON (Jackson2JsonMessageConverter).
 */
public record TicketMensaje(
        String mensajeId,
        String operacion,          // GENERADO | MODIFICADO | ELIMINADO
        Long ticketId,
        String ticketCodigo,
        String eventoCodigo,
        String usuarioId,
        String nombreAsistente,
        String categoria,
        BigDecimal precio,
        String estado,
        String s3Key,
        LocalDateTime fechaEnvio,
        String error               // motivo del fallo cuando el mensaje termina en la cola 2
) {
    public TicketMensaje conError(String motivo) {
        return new TicketMensaje(mensajeId, operacion, ticketId, ticketCodigo, eventoCodigo, usuarioId,
                nombreAsistente, categoria, precio, estado, s3Key, fechaEnvio, motivo);
    }
}
