package com.swiftdrop.gateway.security;

/** auth-service could not say whether a token is still valid. */
public class TokenStateUnavailableException extends RuntimeException {
    public TokenStateUnavailableException(String message) {
        super(message);
    }
}
