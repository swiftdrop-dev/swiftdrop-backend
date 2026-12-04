package com.swiftdrop.gateway.exception;

import com.swiftdrop.gateway.dto.response.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * The client went away (tab closed, page changed) while a response, typically a live event
     * stream, was still being written. There is no one to answer, and the response may already be
     * text/event-stream, so writing a JSON error fails with HttpMessageNotWritableException.
     * Returning nothing is what Spring recommends for this exception.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientDisconnected(AsyncRequestNotUsableException ex) {
        log.debug("Client disconnected before the response completed: {}", ex.getMessage());
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ErrorResponse> handleRateLimitExceeded(RateLimitExceededException ex) {
        ErrorResponse errorResponse = new ErrorResponse(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                "Too Many Requests",
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(errorResponse);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationExceptions(MethodArgumentNotValidException ex) {
        String errorMessage = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining(", "));

        ErrorResponse errorResponse = new ErrorResponse(
                HttpStatus.BAD_REQUEST.value(),
                "Validation Error",
                errorMessage
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorResponse);
    }

    // Framework-level client errors (unknown route, wrong method, bad parameter or body)
    // must not fall through to the 500 catch-all below.
    @ExceptionHandler({
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class,
            ServletRequestBindingException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<ErrorResponse> handleClientError(Exception ex) {
        HttpStatus status = clientErrorStatus(ex);
        String message = clientErrorMessage(ex);
        return ResponseEntity.status(status)
                .body(new ErrorResponse(status.value(), status.getReasonPhrase(), message));
    }

    private static HttpStatus clientErrorStatus(Exception ex) {
        if (ex instanceof org.springframework.web.ErrorResponse errorResponse) {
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
        if (ex instanceof org.springframework.web.ErrorResponse errorResponse
                && errorResponse.getBody().getDetail() != null) {
            return errorResponse.getBody().getDetail();
        }
        return "Bad request";
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneralException(Exception ex) {
        // Logged here (server side only) so unexpected failures are diagnosable.
        log.error("Unhandled exception [type={}]", ex.getClass().getName(), ex);
        // Avoid returning provider, database, or transport details to callers.
        ErrorResponse errorResponse = new ErrorResponse(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "Internal Server Error",
                "An unexpected error occurred"
        );
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorResponse);
    }
}
