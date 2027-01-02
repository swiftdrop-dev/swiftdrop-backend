package com.swiftdrop.notification.exception;

import java.util.Arrays;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, Object>> handleUnauthorized(UnauthorizedException ex) {
        log.warn("Unauthorized request: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "success", false,
                "error", Map.of(
                        "code", "UNAUTHORIZED",
                        "message", ex.getMessage()
                )
        ));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(AccessDeniedException ex) {
        log.warn("Access denied: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "success", false,
                "error", Map.of(
                        "code", "ACCESS_DENIED",
                        "message", ex.getMessage()
                )
        ));
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleResourceNotFound(ResourceNotFoundException ex) {
        log.info("Resource not found: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "success", false,
                "error", Map.of(
                        "code", "NOT_FOUND",
                        "message", ex.getMessage()
                )
        ));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        log.info("Invalid request argument: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "success", false,
                "error", Map.of(
                        "code", "BAD_REQUEST",
                        "message", ex.getMessage()
                )
        ));
    }

    // Framework-level client errors 
    // must not fall through to the 500 catch-all below.
    @ExceptionHandler({
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class,
            ServletRequestBindingException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            ResponseStatusException.class
    })
    public ResponseEntity<Map<String, Object>> handleClientError(Exception ex) {
        HttpStatus status = clientErrorStatus(ex);
        String message = clientErrorMessage(ex);
        log.warn("Client error ({}): {}", status.value(), message);
        return ResponseEntity.status(status).body(Map.of(
                "success", false,
                "error", Map.of("code", status.name(), "message", message)
        ));
    }

    private static HttpStatus clientErrorStatus(Exception ex) {
        if (ex instanceof ErrorResponse errorResponse) {
            return HttpStatus.valueOf(errorResponse.getStatusCode().value());
        }
        return HttpStatus.BAD_REQUEST;
    }

    private static String clientErrorMessage(Exception ex) {
        if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            String message = "Invalid value '" + mismatch.getValue() + "' for parameter '" + mismatch.getName() + "'";
            Class<?> requiredType = mismatch.getRequiredType();
            if (requiredType != null && requiredType.isEnum()) {
                message += ". Allowed values: " + Arrays.toString(requiredType.getEnumConstants());
            }
            return message;
        }
        if (ex instanceof HttpMessageNotReadableException) {
            return "Malformed or unreadable request body";
        }
        if (ex instanceof ErrorResponse errorResponse
                && errorResponse.getBody().getDetail() != null) {
            return errorResponse.getBody().getDetail();
        }
        return "Bad request";
    }

    /**
     * A live-update client went away (tab closed, page changed). Normal for SSE streams: there is no
     * one to answer and the response is text/event-stream, so return nothing (Spring's recommendation)
     * instead of logging an error and attempting a JSON body.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientDisconnected(AsyncRequestNotUsableException ex) {
        log.debug("Client disconnected: {}", ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGenericException(Exception ex) {
        log.error("Unhandled exception in notification-service: {}", ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "success", false,
                "error", Map.of(
                        "code", "INTERNAL_SERVER_ERROR",
                        "message", "An unexpected error occurred while processing the request"
                )
        ));
    }
}
