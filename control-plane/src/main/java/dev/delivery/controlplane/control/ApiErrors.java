package dev.delivery.controlplane.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.delivery.controlplane.rollout.RolloutCommands;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.json.JsonMapper;

@RestControllerAdvice
public class ApiErrors {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Error(String code, String message, Long currentRevision, UUID requestId) {}

    public static void unauthorized(HttpServletResponse response, JsonMapper json) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        send(response, json, 401, "UNAUTHENTICATED", "Supply a valid bearer credential.");
    }

    public static void forbidden(HttpServletResponse response, JsonMapper json) throws IOException {
        send(response, json, 403, "FORBIDDEN", "This action is outside the granted scope.");
    }

    private static void send(HttpServletResponse response, JsonMapper json, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        json.writeValue(response.getOutputStream(), new Error(code, message, null, UUID.randomUUID()));
    }

    static class InvalidRequest extends RuntimeException {}
    static class TooLarge extends RuntimeException {}
    static class MissingRevision extends RuntimeException {}

    @ExceptionHandler(CommandService.Conflict.class)
    ResponseEntity<Error> conflict(CommandService.Conflict ex) {
        boolean stale = ex.currentRevision != null;
        return ResponseEntity.status(stale ? 412 : 409).body(new Error(ex.getMessage(),
                stale ? "Read the current configuration before applying this change."
                        : "Check the command key and current flag state.", ex.currentRevision, UUID.randomUUID()));
    }

    @ExceptionHandler({InvalidRequest.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {
        return error(400, "INVALID_REQUEST", "Check the request fields, headers and parameters.");
    }

    @ExceptionHandler(TooLarge.class)
    ResponseEntity<Error> tooLarge() {
        return error(413, "TOO_LARGE", "Request exceeds 16 KiB.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<Error> media() {
        return error(415, "UNSUPPORTED_MEDIA", "Send application/json.");
    }

    @ExceptionHandler(RolloutCommands.InvalidPolicy.class)
    ResponseEntity<Error> policy() {
        return error(422, "INVALID_POLICY", "Use the guard-v1 rollout policy.");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Error> rule() {
        return error(422, "INVALID_RULE", "Check the flag rule and configuration limits.");
    }

    @ExceptionHandler(MissingRevision.class)
    ResponseEntity<Error> missingRevision() {
        return error(428, "REVISION_REQUIRED", "Supply the current control ETag in If-Match.");
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Error> missing() {
        return error(404, "NOT_FOUND", "Resource not found in this scope.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Error> unavailable() {
        return ResponseEntity.status(503).header("Retry-After", "1").body(
                new Error("STORE_UNAVAILABLE", "Retry with the same command key.", null, UUID.randomUUID()));
    }

    private ResponseEntity<Error> error(int status, String code, String message) {
        return ResponseEntity.status(status).body(new Error(code, message, null, UUID.randomUUID()));
    }
}
