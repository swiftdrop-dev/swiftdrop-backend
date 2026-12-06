package com.swiftdrop.gateway.controller;

import com.sun.net.httpserver.HttpServer;
import com.swiftdrop.gateway.security.AuthenticatedJwtPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class SseProxyControllerTest {

    private HttpServer upstream;
    private String upstreamUrl;
    private final Map<String, Map<String, List<String>>> receivedHeaders = new ConcurrentHashMap<>();

    @BeforeEach
    void startUpstream() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/api/v1/tracking/TRK-1/stream", exchange -> {
            receivedHeaders.put("tracking", Map.copyOf(exchange.getRequestHeaders()));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("event:snapshot\ndata:{\"s\":1}\n\n".getBytes(StandardCharsets.UTF_8));
                body.flush();
                body.write("event:status\ndata:{\"s\":2}\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        upstream.createContext("/api/v1/tracking/TRK-DENIED/stream", exchange -> {
            byte[] body = "{\"error\":\"forbidden\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(403, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.createContext("/api/v1/notifications/stream", exchange -> {
            receivedHeaders.put("notifications", Map.copyOf(exchange.getRequestHeaders()));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write("event:snapshot\ndata:{\"unreadCount\":2}\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        upstream.start();
        upstreamUrl = "http://127.0.0.1:" + upstream.getAddress().getPort();
    }

    @AfterEach
    void stopUpstream() {
        upstream.stop(0);
        SecurityContextHolder.clearContext();
    }

    private SseProxyController controller(String trackingUrl, String notificationUrl) {
        return new SseProxyController(HttpClient.newHttpClient(), trackingUrl, notificationUrl, Duration.ofSeconds(5),
                new com.swiftdrop.gateway.security.TokenRevocationCheck(
                        id -> java.util.Optional.of(new com.swiftdrop.gateway.security.TokenState(true, 0)),
                        java.time.Clock.systemUTC(), Duration.ofSeconds(30), Duration.ofMinutes(5), 100),
                java.time.Clock.systemUTC());
    }

    private static String drain(ResponseEntity<StreamingResponseBody> response) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String header(Map<String, List<String>> headers, String name) {
        return headers.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(entry -> entry.getValue().get(0))
                .findFirst().orElse(null);
    }

    @Test
    @DisplayName("Relays the event stream unbuffered with streaming-safe headers")
    void relaysStream() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tracking/TRK-1/stream");
        request.addHeader("Authorization", "Bearer token-123");

        ResponseEntity<StreamingResponseBody> response = controller(upstreamUrl, "http://unused").proxyStream(request);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_EVENT_STREAM);
        assertThat(response.getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-cache");
        assertThat(drain(response)).isEqualTo("event:snapshot\ndata:{\"s\":1}\n\nevent:status\ndata:{\"s\":2}\n\n");
        assertThat(header(receivedHeaders.get("tracking"), "Authorization")).isEqualTo("Bearer token-123");
        assertThat(header(receivedHeaders.get("tracking"), "Accept")).isEqualTo("text/event-stream");
    }

    @Test
    @DisplayName("Client-supplied identity headers are stripped and replaced by the validated JWT identity")
    void identityHeadersAreDerivedFromJwt() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthenticatedJwtPrincipal("user-42", "customer", "c@x.lk"), null, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/notifications/stream");
        request.addHeader("X-User-Id", "admin-spoof");
        request.addHeader("X-User-Roles", "ADMIN");
        request.addHeader("X-Dispatch-Service-Token", "stolen");

        ResponseEntity<StreamingResponseBody> response = controller("http://unused", upstreamUrl).proxyStream(request);

        assertThat(drain(response)).contains("\"unreadCount\":2");
        Map<String, List<String>> sent = receivedHeaders.get("notifications");
        assertThat(header(sent, "X-User-Id")).isEqualTo("user-42");
        assertThat(header(sent, "X-User-Roles")).isEqualTo("customer");
        assertThat(header(sent, "X-Dispatch-Service-Token")).isNull();
    }

    @Test
    @DisplayName("Downstream authorization failures are passed through unchanged")
    void passesThroughErrors() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tracking/TRK-DENIED/stream");

        ResponseEntity<StreamingResponseBody> response = controller(upstreamUrl, "http://unused").proxyStream(request);

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        assertThat(drain(response)).isEqualTo("{\"error\":\"forbidden\"}");
    }

    @Test
    @DisplayName("An unreachable downstream yields 503 instead of hanging")
    void downstreamUnavailable() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tracking/TRK-1/stream");

        ResponseEntity<StreamingResponseBody> response =
                controller("http://127.0.0.1:" + closedPort, "http://unused").proxyStream(request);

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(drain(response)).contains("DOWNSTREAM_SERVICE_UNAVAILABLE");
    }

    @Test
    @DisplayName("D25: an open stream ends at its next re-check once the user's token is revoked")
    void streamClosesAfterRevocation() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthenticatedJwtPrincipal("user-42", "customer", "c@x.lk", 0), null, List.of()));
        // Each reading of this clock is 21 s after the last, so every chunk triggers a re-check.
        java.time.Clock ticking = new java.time.Clock() {
            private java.time.Instant now = java.time.Instant.parse("2026-12-06T00:00:00Z");
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId z) { return this; }
            @Override public synchronized java.time.Instant instant() { now = now.plusSeconds(21); return now; }
        };
        java.util.concurrent.atomic.AtomicBoolean revoked = new java.util.concurrent.atomic.AtomicBoolean();
        var check = new com.swiftdrop.gateway.security.TokenRevocationCheck(
                id -> java.util.Optional.of(new com.swiftdrop.gateway.security.TokenState(!revoked.get(), revoked.get() ? 1 : 0)),
                ticking, Duration.ofSeconds(1), Duration.ofMinutes(5), 100);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tracking/TRK-1/stream");
        request.addHeader("Authorization", "Bearer token-123");

        var allowed = new SseProxyController(HttpClient.newHttpClient(), upstreamUrl, "http://unused", Duration.ofSeconds(5), check, ticking)
                .proxyStream(request);
        assertThat(drain(allowed)).contains("\"s\":1").contains("\"s\":2");

        revoked.set(true);
        var ended = new SseProxyController(HttpClient.newHttpClient(), upstreamUrl, "http://unused", Duration.ofSeconds(5), check, ticking)
                .proxyStream(request);
        assertThat(drain(ended)).as("nothing relayed after revocation").isEmpty();
    }
}
