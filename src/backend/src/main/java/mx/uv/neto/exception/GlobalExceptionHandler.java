package mx.uv.neto.exception;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

// TRADUCCIÓN CENTRALIZADA DE ERRORES DE VALIDACIÓN Y TRIGGERS DE POSTGRESQL
@RestControllerAdvice
public class GlobalExceptionHandler {

    // Errores de validación Bean Validation en DTOs de entrada
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity manejarValidacionDto(MethodArgumentNotValidException ex) {
        Map<String, String> campos = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            campos.put(error.getField(), error.getDefaultMessage());
        }

        Map<String, Object> cuerpo = crearCuerpoBase(HttpStatus.BAD_REQUEST, "Datos de entrada inválidos.");
        cuerpo.put("errores", campos);
        return ResponseEntity.badRequest().body(cuerpo);
    }

    // Reglas de negocio y excepciones lanzadas por triggers PL/pgSQL
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity manejarErrorBaseDatos(DataAccessException ex) {
        Throwable causaRaiz = NestedExceptionUtils.getMostSpecificCause(ex);
        String detalle = causaRaiz.getMessage() != null ? causaRaiz.getMessage() : ex.getMessage();

        // Extrae el mensaje limpio cuando proviene de un RAISE EXCEPTION en PostgreSQL
        if (detalle != null && detalle.contains("ERROR:")) {
            int inicio = detalle.indexOf("ERROR:") + "ERROR:".length();
            int salto = detalle.indexOf('\n', inicio);
            detalle = (salto > inicio ? detalle.substring(inicio, salto) : detalle.substring(inicio)).trim();
        }

        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(crearCuerpoBase(HttpStatus.UNPROCESSABLE_ENTITY, detalle));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity manejarArgumentoInvalido(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(crearCuerpoBase(HttpStatus.BAD_REQUEST, ex.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity manejarEstadoInvalido(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(crearCuerpoBase(HttpStatus.CONFLICT, ex.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity manejarAccesoDenegado(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(crearCuerpoBase(HttpStatus.FORBIDDEN, "No cuentas con permisos para esta operación."));
    }

    private Map<String, Object> crearCuerpoBase(HttpStatus status, String mensaje) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", OffsetDateTime.now());
        body.put("status", status.value());
        body.put("error", status.getReasonPhrase());
        body.put("mensaje", mensaje);
        return body;
    }
}