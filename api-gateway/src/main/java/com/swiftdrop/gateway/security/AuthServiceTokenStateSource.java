package com.swiftdrop.gateway.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/** Reads GET {auth}/internal/users/{id}/token-state with the gateway's own service credential. */
public final class AuthServiceTokenStateSource implements TokenStateSource {

    static final String HEADER = "X-Gateway-Service-Token";

    private final HttpClient httpClient;
    private final String authServiceUrl;
    private final String serviceToken;
    private final ObjectMapper json = new ObjectMapper();

    public AuthServiceTokenStateSource(HttpClient httpClient, String authServiceUrl, String serviceToken) {
        if (serviceToken == null || serviceToken.isBlank()) {
            throw new IllegalStateException("GATEWAY_SERVICE_TOKEN must be configured for API Gateway");
        }
        this.httpClient = httpClient;
        this.authServiceUrl = authServiceUrl.replaceAll("/+$", "");
        this.serviceToken = serviceToken;
    }

    @Override
    public Optional<TokenState> fetch(String userId) {
        URI uri = URI.create(authServiceUrl + "/internal/users/" + URLEncoder.encode(userId, StandardCharsets.UTF_8) + "/token-state");
        HttpRequest request = HttpRequest.newBuilder(uri).GET().timeout(Duration.ofSeconds(2))
                .header(HEADER, serviceToken).header("Accept", "application/json").build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return Optional.empty();
            }
            if (response.statusCode() != 200) {
                throw new TokenStateUnavailableException("token-state answered " + response.statusCode());
            }
            JsonNode body = json.readTree(response.body());
            if (!body.hasNonNull("active") || !body.hasNonNull("tokenVersion")) {
                throw new TokenStateUnavailableException("token-state answer is incomplete");
            }
            return Optional.of(new TokenState(body.get("active").asBoolean(), body.get("tokenVersion").asInt()));
        } catch (IOException e) {
            throw new TokenStateUnavailableException("token-state unreachable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TokenStateUnavailableException("interrupted");
        }
    }
}
