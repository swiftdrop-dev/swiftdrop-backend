package com.swiftdrop.auth.exception;

/** A token cannot be renewed: the account is inactive or changed, or the session reached its cap. Answered with 401. */
public class TokenRefreshRefusedException extends RuntimeException {
    public TokenRefreshRefusedException(String message) {
        super(message);
    }
}
