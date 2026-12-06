package com.swiftdrop.auth.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Enumeration;
import java.util.List;

/**
 * D25: authenticates the API gateway on /internal/** from a shared credential (GATEWAY_SERVICE_TOKEN), compared in
 * constant time. Only /internal paths are considered; a user token never grants ROLE_GATEWAY_SERVICE. With no
 * credential configured, every presented value is refused.
 */
@Component
public class GatewayServiceAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Gateway-Service-Token";
    public static final String ROLE = "GATEWAY_SERVICE";

    private static final Logger log = LoggerFactory.getLogger(GatewayServiceAuthenticationFilter.class);

    private final String configuredToken;

    public GatewayServiceAuthenticationFilter(@Value("${auth.gateway-service-token:}") String configuredToken) {
        this.configuredToken = configuredToken == null ? "" : configuredToken;
        if (this.configuredToken.isBlank()) {
            log.warn("GATEWAY_SERVICE_TOKEN is not set: /internal endpoints refuse every caller");
        }
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        Enumeration<String> presented = request.getHeaders(HEADER);
        if (presented == null || !presented.hasMoreElements()) {
            chain.doFilter(request, response);
            return;
        }
        String token = presented.nextElement();
        if (presented.hasMoreElements() || !matches(configuredToken, token)) {
            log.warn("Rejected gateway service credential for {}", request.getRequestURI());
            SecurityContextHolder.clearContext();
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid service credential");
            return;
        }
        var authentication = new UsernamePasswordAuthenticationToken(
                "api-gateway", null, List.of(new SimpleGrantedAuthority("ROLE_" + ROLE)));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        chain.doFilter(request, response);
    }

    static boolean matches(String configured, String presented) {
        if (configured == null || configured.isBlank() || presented == null || presented.isBlank()) {
            return false;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return MessageDigest.isEqual(
                    digest.digest(configured.getBytes(StandardCharsets.UTF_8)),
                    digest.digest(presented.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            return false;
        }
    }
}
