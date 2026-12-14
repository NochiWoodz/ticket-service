package cl.duoc.tickets.mensajeria;

import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Endpoints de mensajeria (Semana 8). */
@RestController
@RequestMapping("/api/cola")
public class ColaController {

    private final ColaConsumidorService consumidor;
    private final MensajeColaStore store;

    public ColaController(ColaConsumidorService consumidor, MensajeColaStore store) {
        this.consumidor = consumidor;
        this.store = store;
    }

    /** Endpoint consumidor: lee la cola 1 y guarda los mensajes en Oracle Cloud (tabla TICKETS_COLA_S8). */
    @PostMapping("/consumir")
    public Map<String, Object> consumir(@RequestParam(defaultValue = "20") int max) {
        return consumidor.consumir(max);
    }

    @GetMapping("/estado")
    public Map<String, Object> estado() {
        Map<String, Object> m = new LinkedHashMap<>(consumidor.estado());
        m.put("destinoBD", store.destino());
        return m;
    }

    /** Mensajes con error almacenados en la cola 2 (se leen sin eliminarlos). */
    @GetMapping("/errores")
    public Map<String, Object> errores(@RequestParam(defaultValue = "20") int max) {
        return consumidor.verErrores(max);
    }

    @PostMapping("/simular-mensaje-invalido")
    public Map<String, Object> mensajeInvalido() {
        return consumidor.enviarMensajeInvalido();
    }

    /** Registros guardados en la tabla de Oracle Cloud. */
    @GetMapping("/oracle")
    public Map<String, Object> oracle(@RequestParam(defaultValue = "50") int limite) {
        List<Map<String, Object>> filas = store.listar(limite);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("destinoBD", store.destino());
        m.put("totalEnTabla", store.contar());
        m.put("filas", filas);
        return m;
    }
}
