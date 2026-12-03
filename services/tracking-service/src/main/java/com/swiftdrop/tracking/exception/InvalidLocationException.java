package com.swiftdrop.tracking.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** A location fix that cannot be trusted, such as one timestamped in the future or too long ago. */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidLocationException extends RuntimeException {
    public InvalidLocationException(String message) {
        super(message);
    }
}
