package com.swiftdrop.auth.exception;

/** An account with this email already exists. */
public class DuplicateEmailException extends IllegalArgumentException {
    public DuplicateEmailException() {
        super("Email already registered.");
    }
}
