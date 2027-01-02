package com.swiftdrop.parcel.exception;

import com.swiftdrop.parcel.dto.response.RestErrorResponse;
import com.swiftdrop.parcel.otp.OtpChallengeCooldownException;
import com.swiftdrop.parcel.otp.OtpDeliveryUnavailableException;
import com.swiftdrop.parcel.photo.DeliveryPhotoProofConflictException;
import com.swiftdrop.parcel.photo.InvalidDeliveryPhotoException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.validation.FieldError;

@RestControllerAdvice
public class ParcelRestExceptionHandler {

    @ExceptionHandler(ParcelNotFoundException.class)
    public ResponseEntity<RestErrorResponse> handleNotFound(ParcelNotFoundException exception) {
        return error(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(AuthenticationRequiredException.class)
    public ResponseEntity<RestErrorResponse> handleAuthenticationRequired(AuthenticationRequiredException exception) {
        return error(HttpStatus.UNAUTHORIZED, exception.getMessage());
    }

    @ExceptionHandler(PricingUnavailableException.class)
    public ResponseEntity<RestErrorResponse> handlePricingUnavailable(PricingUnavailableException exception) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
    }

    @ExceptionHandler(PricingRejectedException.class)
    public ResponseEntity<RestErrorResponse> handlePricingRejected(PricingRejectedException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(AssignmentConflictException.class)
    public ResponseEntity<RestErrorResponse> handleConflict(AssignmentConflictException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(ParcelStatusConflictException.class)
    public ResponseEntity<RestErrorResponse> handleStatusConflict(ParcelStatusConflictException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(DeliveryPhotoProofConflictException.class)
    public ResponseEntity<RestErrorResponse> handlePhotoProofConflict(
            DeliveryPhotoProofConflictException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(CourierAssignmentMismatchException.class)
    public ResponseEntity<RestErrorResponse> handleCourierAssignmentMismatch(
            CourierAssignmentMismatchException exception) {
        return error(HttpStatus.FORBIDDEN, exception.getMessage());
    }

    @ExceptionHandler(OtpChallengeCooldownException.class)
    public ResponseEntity<RestErrorResponse> handleOtpCooldown(OtpChallengeCooldownException exception) {
        return error(HttpStatus.TOO_MANY_REQUESTS, exception.getMessage());
    }

    @ExceptionHandler(OtpDeliveryUnavailableException.class)
    public ResponseEntity<RestErrorResponse> handleOtpDeliveryUnavailable(OtpDeliveryUnavailableException exception) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
    }

    @ExceptionHandler({
            InvalidRequestException.class,
            InvalidDeliveryPhotoException.class,
            MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<RestErrorResponse> handleBadRequest(Exception exception) {
        String message;
        if (exception instanceof InvalidRequestException) {
            message = exception.getMessage();
        } else if (exception instanceof MethodArgumentNotValidException invalid
                && !invalid.getBindingResult().getFieldErrors().isEmpty()) {
            // The constraint messages are fixed texts from the request classes; rejected values are never echoed.
            message = invalid.getBindingResult().getFieldErrors().stream()
                    .map(FieldError::getDefaultMessage)
                    .filter(Objects::nonNull)
                    .distinct().sorted()
                    .collect(Collectors.joining("; "));
            if (message.isBlank()) {
                message = "Request parameters or body are invalid";
            }
        } else {
            message = "Request parameters or body are invalid";
        }
        return error(HttpStatus.BAD_REQUEST, message);
    }

    private ResponseEntity<RestErrorResponse> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new RestErrorResponse(
                Instant.now(), status.value(), status.getReasonPhrase(), message));
    }
}
