package com.swiftdrop.gateway.security;

import java.security.Principal;

/** Identity established only after validating an Auth Service JWT. */
public record AuthenticatedJwtPrincipal(String subject, String role, String email, int tokenVersion) implements Principal {

    public AuthenticatedJwtPrincipal(String subject, String role, String email) {
        this(subject, role, email, 0);
    }

    public AuthenticatedJwtPrincipal(String subject, String role) {
        this(subject, role, null, 0);
    }

    @Override
    public String getName() {
        return subject;
    }
}

