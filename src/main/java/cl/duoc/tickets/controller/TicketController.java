package cl.duoc.tickets.controller;

import cl.duoc.tickets.dto.GenerarTicketRequest;
import cl.duoc.tickets.dto.ModificarTicketRequest;
import cl.duoc.tickets.dto.TicketResponse;
import cl.duoc.tickets.mensajeria.ColaPublisher;
import cl.duoc.tickets.mensajeria.TicketMensaje;
import cl.duoc.tickets.model.EstadoTicket;
import cl.duoc.tickets.service.TicketService;
import cl.duoc.tickets.service.TicketService.ArchivoDescargado;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/tickets")
public class TicketController {

    private final TicketService service;
    private final ColaPublisher cola;

    public TicketController(TicketService service, ColaPublisher cola) {
        this.service = service;
        this.cola = cola;
    }

    /**
     * 1. Generar ticket: crea el PDF, lo sube a S3 y envia el ticket a la cola 1 de RabbitMQ
     * (si el envio falla, el ticket queda en la cola 2). El resultado viaja en la cabecera X-Cola.
     * simularFalloCola=true publica con una routing key sin binding para demostrar el paso a la cola 2.
     */
    @PostMapping
    public ResponseEntity<TicketResponse> generar(@Valid @RequestBody GenerarTicketRequest req,
                                                  @RequestParam(required = false) Boolean subirS3,
                                                  @RequestParam(defaultValue = "false") boolean simularFalloCola) {
        TicketResponse t = service.generar(req, subirS3);
        ColaPublisher.ResultadoEnvio r = cola.publicar(mensaje("GENERADO", t), simularFalloCola);
        return ResponseEntity.status(HttpStatus.CREATED).header("X-Cola", r.header()).body(t);
    }

    /** 2a. Subir (o re-subir) un ticket a S3 desde EFS. */
    @PostMapping("/{id}/subir")
    public TicketResponse subir(@PathVariable Long id) {
        return service.subir(id);
    }

    /** 2b. Subir a S3 todos los tickets pendientes. */
    @PostMapping("/subir-pendientes")
    public Map<String, Object> subirPendientes() {
        List<TicketResponse> subidos = service.subirPendientes();
        return Map.of("cantidad", subidos.size(), "tickets", subidos);
    }

    /** 3a. Descargar un ticket especifico desde S3 (PDF). */
    @GetMapping("/{id}/descargar")
    public ResponseEntity<byte[]> descargar(@PathVariable Long id) {
        return archivo(service.descargar(id), MediaType.APPLICATION_PDF);
    }

    /** 3b. Descargar todos los tickets de un usuario y/o evento desde S3 (ZIP). */
    @GetMapping("/descargar")
    public ResponseEntity<byte[]> descargarPorFiltro(@RequestParam(required = false) String eventoCodigo,
                                                     @RequestParam(required = false) String usuarioId) {
        return archivo(service.descargarZip(eventoCodigo, usuarioId), MediaType.parseMediaType("application/zip"));
    }

    /** 4. Modificar detalles del ticket: regenera el PDF y actualiza el objeto en S3. */
    @PutMapping("/{id}")
    public ResponseEntity<TicketResponse> modificar(@PathVariable Long id, @Valid @RequestBody ModificarTicketRequest req) {
        TicketResponse t = service.modificar(id, req);
        ColaPublisher.ResultadoEnvio r = cola.publicar(mensaje("MODIFICADO", t), false);
        return ResponseEntity.ok().header("X-Cola", r.header()).body(t);
    }

    /** 5. Eliminar ticket: borra de S3, EFS y BD (queda registro en el historial). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> eliminar(@PathVariable Long id) {
        TicketResponse t = service.obtener(id);
        service.eliminar(id);
        ColaPublisher.ResultadoEnvio r = cola.publicar(mensaje("ELIMINADO", t), false);
        return ResponseEntity.noContent().header("X-Cola", r.header()).build();
    }

    private static TicketMensaje mensaje(String operacion, TicketResponse t) {
        return new TicketMensaje(UUID.randomUUID().toString(), operacion, t.id(), t.codigo(), t.eventoCodigo(),
                t.usuarioId(), t.nombreAsistente(), t.categoria(), t.precio(),
                t.estado() != null ? t.estado().name() : null, t.s3Key(), LocalDateTime.now(), null);
    }

    @GetMapping("/{id}")
    public TicketResponse obtener(@PathVariable Long id) {
        return service.obtener(id);
    }

    @GetMapping
    public List<TicketResponse> listar(@RequestParam(required = false) String eventoCodigo,
                                       @RequestParam(required = false) String usuarioId,
                                       @RequestParam(required = false) EstadoTicket estado) {
        return service.listar(eventoCodigo, usuarioId, estado);
    }

    private ResponseEntity<byte[]> archivo(ArchivoDescargado a, MediaType tipo) {
        return ResponseEntity.ok()
                .contentType(tipo)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(a.nombre()).build().toString())
                .header("X-Checksum-SHA256", a.sha256())
                .contentLength(a.contenido().length)
                .body(a.contenido());
    }
}
