package com.swiftdrop.gateway.controller;

import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.swiftdrop.gateway.security.AuthenticatedJwtPrincipal;

import jakarta.servlet.http.HttpServletRequest;


final class ForwardedRequestHeaders {

    static final Set<String> FORWARDED = Set.of(
            HttpHeaders.AUTHORIZATION.toLowerCase(Locale.ROOT),
            HttpHeaders.ACCEPT.toLowerCase(Locale.ROOT),
            HttpHeaders.CONTENT_TYPE.toLowerCase(Locale.ROOT),
            HttpHeaders.IF_MATCH.toLowerCase(Locale.ROOT),
            HttpHeaders.IF_NONE_MATCH.toLowerCase(Locale.ROOT),
            HttpHeaders.IF_MODIFIED_SINCE.toLowerCase(Locale.ROOT),
            HttpHeaders.IF_UNMODIFIED_SINCE.toLowerCase(Locale.ROOT),
            "idempotency-key",
            "x-api-key"
    );

    private ForwardedRequestHeaders() {
    }

    static void copy(HttpServletRequest request, HttpHeaders headers) {
        Enumeration<String> headerNames = request.getHeaderNames();
        while (headerNames != null && headerNames.hasMoreElements()) {
            String name = headerNames.nextElement();
            if (name == null || !FORWARDED.contains(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            Enumeration<String> values = request.getHeaders(name);
            while (values.hasMoreElements()) {
                headers.add(name, values.nextElement());
            }
        }

        // Strip any client-supplied user identity headers to prevent spoofing
        headers.remove("X-User-Id");
        headers.remove("x-user-id");
        headers.remove("X-User-Roles");
        headers.remove("x-user-roles");
        headers.remove("X-User-Email");
        headers.remove("x-user-email");
        headers.remove("X-Dispatch-Service-Token");
        headers.remove("x-dispatch-service-token");

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedJwtPrincipal principal) {
            headers.set("X-User-Id", principal.subject());
            headers.set("X-User-Roles", principal.role());
            if (principal.email() != null && !principal.email().isBlank()) {
                headers.set("X-User-Email", principal.email());
            }
        }
    }
}
