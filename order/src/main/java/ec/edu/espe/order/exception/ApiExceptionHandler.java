package ec.edu.espe.order.exception;

import ec.edu.espe.order.client.UpstreamUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.transaction.TransactionException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);


    @ExceptionHandler(BussinessException.class)
    public ResponseEntity<ApiError> business(BussinessException exception, HttpServletRequest request) {
        return response(exception.getStatus(), exception.getMessage(), request, Map.of());
    }

    @ExceptionHandler(ProductIssueException.class)
    public ResponseEntity<ApiError> productIssue(ProductIssueException exception, HttpServletRequest request) {
        HttpStatus status = exception.getStatus();
        return ResponseEntity.status(status).body(ApiError.builder()
                .timestamp(Instant.now())
                .status(status.value())
                .error(status.getReasonPhrase())
                .message(exception.getMessage())
                .path(request.getRequestURI())
                .fieldErrors(Map.of())
                .code(exception.getCode())
                .productIds(exception.getProductIds())
                .build());
    }

    @ExceptionHandler(PendingOrderLimitException.class)
    public ResponseEntity<ApiError> pendingLimit(PendingOrderLimitException exception, HttpServletRequest request) {
        HttpStatus status = exception.getStatus();
        return ResponseEntity.status(status).body(ApiError.builder()
                .timestamp(Instant.now())
                .status(status.value())
                .error(status.getReasonPhrase())
                .message(exception.getMessage())
                .path(request.getRequestURI())
                .fieldErrors(Map.of())
                .code(exception.getCode())
                .build());
    }

    @ExceptionHandler(UpstreamUnavailableException.class)
    public ResponseEntity<ApiError> upstreamUnavailable(UpstreamUnavailableException exception,
                                                        HttpServletRequest request) {
        log.warn("Dependency unavailable: {}", exception.getMessage());
        return response(HttpStatus.SERVICE_UNAVAILABLE, "Servicio no disponible, intente nuevamente", request,
                Map.of());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> validation(MethodArgumentNotValidException exception, HttpServletRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors().forEach(
                e -> errors.putIfAbsent(e.getField(), e.getDefaultMessage()));
        return response(HttpStatus.BAD_REQUEST, "Datos de entrada inválidos", request, errors);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> malformed(Exception exception, HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "JSON, tipo de dato o UUID inválido", request, Map.of());
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> concurrency(OptimisticLockingFailureException exception,
                                                HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "La orden fue modificada por otra operación", request, Map.of());
    }

    /**
     * Database failures that reach the web layer. Known rule violations become client errors, any other integrity
     * violation is a generic conflict, and the rest a generic 500. The SQL, the constraint names and the driver
     * message are only logged, never returned.
     */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ApiError> database(Exception exception, HttpServletRequest request) {
        Optional<BussinessException> rule = DatabaseRules.translate(exception, HttpStatus.UNPROCESSABLE_ENTITY);
        if (rule.isPresent()) {
            return response(rule.get().getStatus(), rule.get().getMessage(), request, Map.of());
        }
        log.error("Database failure on {} {}", request.getMethod(), request.getRequestURI(), exception);
        if (exception instanceof DataIntegrityViolationException) {
            return response(HttpStatus.CONFLICT, "La operación entra en conflicto con los datos existentes",
                    request, Map.of());
        }
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "Error interno del servidor", request, Map.of());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> constraintViolation(ConstraintViolationException exception,
                                                        HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Datos de entrada inválidos", request, Map.of());
    }

    @ExceptionHandler(PropertyReferenceException.class)
    public ResponseEntity<ApiError> unknownProperty(PropertyReferenceException exception,
                                                    HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Parámetro de ordenamiento inválido", request, Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception exception, HttpServletRequest request) throws Exception {
        if (exception instanceof AccessDeniedException || exception instanceof AuthenticationException) {
            throw exception;
        }
        if (exception instanceof ErrorResponse errorResponse) {
            HttpStatus status = HttpStatus.valueOf(errorResponse.getStatusCode().value());
            return response(status, status.getReasonPhrase(), request, Map.of());
        }
        log.error("Unhandled exception on {} {}", request.getMethod(), request.getRequestURI(), exception);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "Error interno del servidor", request, Map.of());
    }

    private ResponseEntity<ApiError> response(HttpStatus status, String message,
                                              HttpServletRequest request, Map<String, String> errors) {
        return ResponseEntity.status(status).body(ApiError.builder()
                .timestamp(Instant.now())
                .status(status.value())
                .error(status.getReasonPhrase())
                .message(message)
                .path(request.getRequestURI())
                .fieldErrors(errors)
                .build());
    }
}
