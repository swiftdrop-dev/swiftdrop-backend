package com.swiftdrop.gateway.security;

/** D25: an account's state as auth-service reports it. */
public record TokenState(boolean active, int tokenVersion) {
}
