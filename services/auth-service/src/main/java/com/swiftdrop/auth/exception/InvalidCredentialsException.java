package com.swiftdrop.auth.exception;

/** Sign-in refused. The message must not reveal whether the email or the password was wrong. */
public class InvalidCredentialsException extends IllegalArgumentException {
    public InvalidCredentialsException() {
        super("Invalid email or password.");
    }
}
