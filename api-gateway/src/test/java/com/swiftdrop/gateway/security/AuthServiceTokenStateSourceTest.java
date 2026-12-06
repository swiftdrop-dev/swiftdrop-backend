package com.swiftdrop.gateway.security;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthServiceTokenStateSourceTest {

    private HttpServer auth;
    private final AtomicReference<String> presented = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body = "{\"active\":true,\"tokenVersion\":3}";

    @BeforeEach
    void start() throws Exception {
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth.createContext("/", exchange -> {
            presented.set(exchange.getRequestHeaders().getFirst("X-Gateway-Service-Token"));
            path.set(exchange.getRequestURI().getRawPath());
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, status == 404 ? -1 : b.length);
            if (status != 404) exchange.getResponseBody().write(b);
            exchange.close();
        });
        auth.start();
    }

    @AfterEach
    void stop() {
        auth.stop(0);
    }

    private AuthServiceTokenStateSource source() {
        return new AuthServiceTokenStateSource(HttpClient.newHttpClient(), "http://127.0.0.1:" + auth.getAddress().getPort() + "/", "svc-credential");
    }

    @Test
    void readsTheStateWithTheGatewayCredential() {
        assertThat(source().fetch("user/1")).contains(new TokenState(true, 3));
        assertThat(presented.get()).isEqualTo("svc-credential");
        assertThat(path.get()).isEqualTo("/internal/users/user%2F1/token-state");
    }

    @Test
    void anUnknownUserIsEmpty() {
        status = 404;
        assertThat(source().fetch("ghost")).isEqualTo(Optional.empty());
    }

    @Test
    void errorsAndIncompleteAnswersAreUnavailable() {
        status = 500;
        assertThatThrownBy(() -> source().fetch("u")).isInstanceOf(TokenStateUnavailableException.class);
        status = 200;
        body = "{\"active\":true}";
        assertThatThrownBy(() -> source().fetch("u")).isInstanceOf(TokenStateUnavailableException.class);
        auth.stop(0);
        assertThatThrownBy(() -> source().fetch("u")).isInstanceOf(TokenStateUnavailableException.class);
    }

    @Test
    void aMissingCredentialStopsStartup() {
        assertThatThrownBy(() -> new AuthServiceTokenStateSource(HttpClient.newHttpClient(), "http://x", " "))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GATEWAY_SERVICE_TOKEN");
    }
}
