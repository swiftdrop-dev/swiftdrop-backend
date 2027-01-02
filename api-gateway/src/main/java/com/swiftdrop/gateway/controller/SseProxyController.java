package com.swiftdrop.gateway.controller;

import com.swiftdrop.gateway.security.AuthenticatedJwtPrincipal;
import com.swiftdrop.gateway.security.TokenRevocationCheck;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Clock;
import java.time.Instant;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;


@RestController
public class SseProxyController {

    private static final Logger log = LoggerFactory.getLogger(SseProxyController.class);
    private static final int MAX_ERROR_BODY_BYTES = 16 * 1024;

    private final HttpClient httpClient;
    private final String trackingServiceUrl;
    private final String notificationServiceUrl;
    private final Duration responseHeadersTimeout;
    private final TokenRevocationCheck revocationCheck;
    private final Clock clock;

    /** D25: how often an open stream re-checks that its token was not revoked (checked as data or heartbeats pass). */
    static final Duration RECHECK_EVERY = Duration.ofSeconds(20);

    @Autowired
    public SseProxyController(
            @Value("${services.tracking.url:http://localhost:8087}") String trackingServiceUrl,
            @Value("${services.notification.url:http://localhost:8088}") String notificationServiceUrl,
            @Value("${gateway.sse.response-headers-timeout:15s}") Duration responseHeadersTimeout,
            TokenRevocationCheck revocationCheck) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
                trackingServiceUrl, notificationServiceUrl, responseHeadersTimeout, revocationCheck, Clock.systemUTC());
    }

    SseProxyController(HttpClient httpClient, String trackingServiceUrl, String notificationServiceUrl,
                       Duration responseHeadersTimeout, TokenRevocationCheck revocationCheck, Clock clock) {
        this.httpClient = httpClient;
        this.trackingServiceUrl = trackingServiceUrl;
        this.notificationServiceUrl = notificationServiceUrl;
        this.responseHeadersTimeout = responseHeadersTimeout;
        this.revocationCheck = Objects.requireNonNull(revocationCheck, "revocationCheck");
        this.clock = clock;
    }

    @GetMapping({
            "/api/v1/tracking/{trackingNumber}/stream",
            "/api/v1/tracking/public/{trackingNumber}/stream",
            "/api/v1/notifications/stream"
    })
    public ResponseEntity<StreamingResponseBody> proxyStream(HttpServletRequest request) throws InterruptedException {
        String path = request.getRequestURI();
        String query = request.getQueryString();
        String baseUrl = path.startsWith("/api/v1/notifications/") ? notificationServiceUrl : trackingServiceUrl;
        URI target = URI.create(baseUrl + path + (query != null ? "?" + query : ""));

        HttpHeaders forwarded = new HttpHeaders();
        ForwardedRequestHeaders.copy(request, forwarded);
        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                .GET()
                // Bounds the wait for response headers only; the streamed body itself has no timeout.
                .timeout(responseHeadersTimeout);
        forwarded.forEach((name, values) -> {
            if (!HttpHeaders.ACCEPT.equalsIgnoreCase(name)) {
                values.forEach(value -> builder.header(name, value));
            }
        });
        builder.header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE);

        HttpResponse<InputStream> upstream;
        try {
            upstream = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException ex) {
            log.warn("Stream downstream timed out [path={}]", path);
            return error(504, "GATEWAY_TIMEOUT", "Downstream service timed out");
        } catch (IOException ex) {
            log.warn("Stream downstream unavailable [path={}, errorType={}]", path, ex.getClass().getSimpleName());
            return error(503, "DOWNSTREAM_SERVICE_UNAVAILABLE", "Downstream service unavailable");
        }

        if (upstream.statusCode() != 200) {
            // Authorization and validation failures (401/403/404/429/503) are passed through unchanged.
            byte[] body = readBounded(upstream.body());
            String contentType = upstream.headers().firstValue(HttpHeaders.CONTENT_TYPE)
                    .orElse(MediaType.APPLICATION_JSON_VALUE);
            ResponseEntity.BodyBuilder response = ResponseEntity.status(upstream.statusCode())
                    .header(HttpHeaders.CONTENT_TYPE, contentType);
            upstream.headers().firstValue(HttpHeaders.RETRY_AFTER)
                    .ifPresent(value -> response.header(HttpHeaders.RETRY_AFTER, value));
            return response.body(out -> out.write(body));
        }

        InputStream events = upstream.body();
        AuthenticatedJwtPrincipal user = currentUser();
        StreamingResponseBody relay = out -> {
            byte[] buffer = new byte[8192];
            Instant checkedAt = clock.instant();
            try (events) {
                int read;
                while ((read = events.read(buffer)) != -1) {
                    if (user != null && !clock.instant().isBefore(checkedAt.plus(RECHECK_EVERY))) {
                        checkedAt = clock.instant();
                        if (revocationCheck.check(user.subject(), user.tokenVersion()) != TokenRevocationCheck.Decision.ALLOW) {
                            // Revoked (or unverifiable): end the stream; the client's reconnect is checked afresh.
                            log.info("Stream closed: token no longer accepted [path={}]", path);
                            break;
                        }
                    }
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException ex) {
                // Client disconnected or downstream closed: closing the upstream 
                // lets the downstream service release the stream.
                log.debug("Stream relay ended [path={}]: {}", path, ex.getMessage());
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                // Disables response buffering in nginx-style reverse proxies in front of the gateway
                .header("X-Accel-Buffering", "no")
                .body(relay);
    }

    private static AuthenticatedJwtPrincipal currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AuthenticatedJwtPrincipal p ? p : null;
    }

    private static byte[] readBounded(InputStream body) {
        try (body) {
            return body.readNBytes(MAX_ERROR_BODY_BYTES);
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    private static ResponseEntity<StreamingResponseBody> error(int status, String code, String message) {
        byte[] body = ("{\"success\":false,\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(out -> out.write(body));
    }
}
