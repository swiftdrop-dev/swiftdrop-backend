package com.swiftdrop.gateway.controller;

import com.swiftdrop.gateway.security.AuthenticatedJwtPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@RestController
public class GatewayProxyController {

    private static final Logger log = LoggerFactory.getLogger(GatewayProxyController.class);

    private static final Set<String> HOP_BY_HOP_RESPONSE_HEADERS = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-connection", "te", "trailer",
            "transfer-encoding", "upgrade");

    private static final Set<String> ADMIN = Set.of("ADMIN");
    private static final Set<String> ADMIN_OR_DISPATCHER = Set.of("ADMIN", "DISPATCHER", "STAFF");
    private static final Set<String> COURIER_OR_ADMIN = Set.of("COURIER", "ADMIN");
    private static final Set<String> COURIER_DIRECTORY_READERS = Set.of("DISPATCHER", "ADMIN");

    private final RestClient restClient;
    /** Path prefix to the base URL of the service that owns it. */
    private final Map<String, String> routes;

    @Autowired
    public GatewayProxyController(
            @Value("${services.merchant.url:http://localhost:8084}") String merchantServiceUrl,
            @Value("${services.dispatch.url:http://localhost:8085}") String dispatchServiceUrl,
            @Value("${services.auth.url:http://localhost:8081}") String authServiceUrl,
            @Value("${services.parcel.url:http://localhost:8082}") String parcelServiceUrl,
            @Value("${services.courier.url:http://localhost:8086}") String courierServiceUrl,
            @Value("${services.pricing.url:http://localhost:8083}") String pricingServiceUrl,
            @Value("${services.tracking.url:http://localhost:8087}") String trackingServiceUrl,
            @Value("${services.notification.url:http://localhost:8088}") String notificationServiceUrl,
            @Value("${services.reporting.url:http://localhost:8090}") String reportingServiceUrl) {
        this(Map.ofEntries(
                Map.entry("/api/v1/merchants", merchantServiceUrl),
                Map.entry("/api/v1/dispatch", dispatchServiceUrl),
                Map.entry("/api/v1/auth", authServiceUrl),
                Map.entry("/api/v1/parcels", parcelServiceUrl),
                Map.entry("/api/v1/couriers", courierServiceUrl),
                Map.entry("/api/v1/pricing", pricingServiceUrl),
                Map.entry("/api/v1/zones", pricingServiceUrl),
                Map.entry("/api/v1/receipts", pricingServiceUrl),
                Map.entry("/api/v1/tracking", trackingServiceUrl),
                Map.entry("/api/v1/notifications", notificationServiceUrl),
                Map.entry("/api/v1/reports", reportingServiceUrl)), defaultRestClient());
    }

    GatewayProxyController(Map<String, String> routes, RestClient restClient) {
        this.routes = Map.copyOf(routes);
        this.restClient = restClient;
    }

    private static RestClient defaultRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(60));
        return RestClient.builder().requestFactory(factory).build();
    }

    @RequestMapping(value = {
            "/api/v1/merchants/**",
            "/api/v1/dispatch/**",
            "/api/v1/auth/**",
            "/api/v1/parcels/**",
            "/api/v1/couriers/**",
            "/api/v1/pricing/**",
            "/api/v1/zones/**",
            "/api/v1/receipts/**",
            "/api/v1/tracking/**",
            "/api/v1/notifications/**",
            "/api/v1/reports/**"
    },
            method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE})
    public ResponseEntity<byte[]> proxyRequest(
            HttpMethod method,
            HttpServletRequest request,
            @RequestBody(required = false) byte[] body) {

        String rawPath = request.getRequestURI();
        String path;
        try {
            // Services match routes on the decoded path, so the checks here must look at the same thing:
            // "/auth/%61dmin" is "/auth/admin".
            path = UriUtils.decode(rawPath, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Malformed request path");
        }

        ResponseEntity<byte[]> refusal = checkAccess(path);
        if (refusal != null) {
            return refusal;
        }

        String targetBaseUrl = routes.entrySet().stream()
                .filter(route -> isUnder(path, route.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
        if (targetBaseUrl == null) {
            return ResponseEntity.notFound().build();
        }

        String query = request.getQueryString();
        String targetUrl = targetBaseUrl + rawPath + (query != null ? "?" + query : "");
        log.debug("Proxying {} {}", method, rawPath);

        byte[] payload;
        try {
            payload = body != null && body.length > 0 ? body : request.getInputStream().readAllBytes();
        } catch (IOException ex) {
            // Forwarding an empty body instead would turn a broken upload into a different request.
            log.warn("Could not read request body [method={}, path={}]: {}", method, rawPath, ex.getMessage());
            return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Request body could not be read");
        }

        try {
            return restClient.method(method)
                    .uri(URI.create(targetUrl))
                    .headers(httpHeaders -> copyHeaders(request, httpHeaders))
                    .body(payload)
                    .exchange((clientRequest, clientResponse) -> ResponseEntity.status(clientResponse.getStatusCode())
                            .headers(endToEndHeaders(clientResponse.getHeaders()))
                            .body(clientResponse.bodyTo(byte[].class)));
        } catch (ResourceAccessException ex) {
            if (isTimeout(ex)) {
                log.warn("Downstream service timed out [method={}, path={}]", method, rawPath);
                return error(HttpStatus.GATEWAY_TIMEOUT, "GATEWAY_TIMEOUT", "Downstream service timed out");
            }
            log.warn("Downstream service unavailable [method={}, path={}]", method, rawPath);
            return downstreamUnavailable();
        } catch (Exception ex) {
            log.warn("Proxy request failed [method={}, path={}]", method, rawPath, ex);
            return downstreamUnavailable();
        }
    }

    private static boolean isTimeout(ResourceAccessException ex) {
        Throwable cause = ex.getCause();
        return cause instanceof SocketTimeoutException
                || (cause != null && cause.getClass().getSimpleName().contains("Timeout"))
                || (ex.getMessage() != null && ex.getMessage().toLowerCase(Locale.ROOT).contains("timeout"));
    }

    private static HttpHeaders endToEndHeaders(HttpHeaders downstream) {
        HttpHeaders headers = new HttpHeaders();
        downstream.forEach((name, values) -> {
            if (!HOP_BY_HOP_RESPONSE_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                headers.put(name, values);
            }
        });
        return headers;
    }

    void copyHeaders(HttpServletRequest request, HttpHeaders headers) {
        ForwardedRequestHeaders.copy(request, headers);
    }

    /**
     * First line of role checks; every service repeats its own.
     *
     * @return the refusal to send, or null when the request may go on
     */
    private static ResponseEntity<byte[]> checkAccess(String path) {
        if (path.startsWith("/api/v1/auth/admin")
                || path.startsWith("/api/v1/merchants/admin")
                || path.startsWith("/api/v1/zones/admin")
                || isUnder(path, "/api/v1/reports/merchant-volume")) {
            return requireRole(ADMIN, "Admin role required");
        }
        if (path.startsWith("/api/v1/parcels/admin") || path.startsWith("/api/v1/reports")) {
            return requireRole(ADMIN_OR_DISPATCHER, "Admin or Dispatcher role required");
        }
        if (isUnder(path, "/api/v1/couriers/me") || path.startsWith("/api/v1/tracking/couriers/me/")) {
            return requireRole(COURIER_OR_ADMIN, "Access denied");
        }
        if (isUnder(path, "/api/v1/couriers")) {
            return requireRole(COURIER_DIRECTORY_READERS, "Access denied");
        }
        return null;
    }

    private static ResponseEntity<byte[]> requireRole(Set<String> allowed, String refusalMessage) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedJwtPrincipal principal)) {
            return error(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        String role = principal.role() != null ? principal.role().toUpperCase(Locale.ROOT) : "";
        return allowed.contains(role) ? null : error(HttpStatus.FORBIDDEN, "FORBIDDEN", refusalMessage);
    }

    /** True for the prefix itself and anything below it, but not for a longer name that starts the same way. */
    private static boolean isUnder(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private static ResponseEntity<byte[]> downstreamUnavailable() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_SERVICE_UNAVAILABLE", "Downstream service unavailable");
    }

    /** Codes and messages are constants from this class, so they need no JSON escaping. */
    private static ResponseEntity<byte[]> error(HttpStatus status, String code, String message) {
        String json = "{\"success\":false,\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}";
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.getBytes(StandardCharsets.UTF_8));
    }
}
