package com.swiftdrop.merchant.client;

import com.sun.net.httpserver.HttpServer;
import com.swiftdrop.merchant.exception.UpstreamServiceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParcelServiceClientTest {

    private static final String SECRET = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsZoneCodesAndReturnsTheParcelServicesFee() throws IOException {
        AtomicReference<String> body = new AtomicReference<>();
        ParcelServiceClient client = clientAnswering(201,
                "{\"id\":\"prc_1\",\"trackingNumber\":\"SWF-2026-0000ABCD\",\"status\":\"CREATED\",\"totalFee\":540.00}", body);

        ParcelServiceClient.BookParcelResult result = book(client);

        assertThat(result.parcelId()).isEqualTo("prc_1");
        assertThat(result.trackingNumber()).isEqualTo("SWF-2026-0000ABCD");
        assertThat(result.totalFee()).isEqualByComparingTo(new BigDecimal("540.00"));
        assertThat(body.get()).contains("\"fromZoneCode\":\"ZONE_WP_COLOMBO\"").contains("\"toZoneCode\":\"ZONE_SP_GALLE\"");
    }

    @Test
    void rejectedBookingIsReportedNotFabricated() throws IOException {
        ParcelServiceClient client = clientAnswering(400,
                "{\"status\":400,\"message\":\"Recipient phone is invalid\"}", new AtomicReference<>());

        assertThatThrownBy(() -> book(client))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Parcel booking was rejected: Recipient phone is invalid");
    }

    @Test
    void unavailableParcelServiceFailsTheOrder() throws IOException {
        ParcelServiceClient client = clientAnswering(503, "{}", new AtomicReference<>());

        assertThatThrownBy(() -> book(client)).isInstanceOf(UpstreamServiceException.class);
    }

    @Test
    void unreachableParcelServiceFailsTheOrder() {
        ParcelServiceClient client = new ParcelServiceClient("http://127.0.0.1:1", SECRET);

        assertThatThrownBy(() -> book(client)).isInstanceOf(UpstreamServiceException.class);
    }

    @Test
    void mapsDistrictsAndCitiesToPricingZones() {
        assertThat(ServiceZones.codeFor("Gampaha", "Negombo")).isEqualTo("ZONE_WP_SUBURB");
        assertThat(ServiceZones.codeFor(null, "Kandy")).isEqualTo("ZONE_CP_KANDY");
        assertThat(ServiceZones.codeFor("Unknown", "Matara")).isEqualTo("ZONE_SP_GALLE");
        assertThat(ServiceZones.codeFor("", "")).isEqualTo("ZONE_WP_COLOMBO");
    }

    @Test
    void recipientEmailIsForwardedOnlyWhenGiven() throws Exception {
        AtomicReference<String> captured = new AtomicReference<>();
        ParcelServiceClient client = clientAnswering(201,
                "{\"id\":\"prc_1\",\"trackingNumber\":\"SWF-2026-1\",\"status\":\"CREATED\",\"totalFee\":450}", captured);
        client.bookParcel("42c7e74e-3bf3-45fb-8423-6818000b32bf", "Alice", "+94770000000", "Drop St, Galle",
                "Pickup St, Colombo", "Shoes", new BigDecimal("1.5"), "STANDARD", false, "COD",
                "ZONE_WP_COLOMBO", "ZONE_SP_GALLE", "alice@example.test");
        assertThat(captured.get()).contains("\"recipientEmail\":\"alice@example.test\"");
        book(client);
        assertThat(captured.get()).doesNotContain("recipientEmail");
    }

    private static ParcelServiceClient.BookParcelResult book(ParcelServiceClient client) {
        return client.bookParcel("42c7e74e-3bf3-45fb-8423-6818000b32bf", "Alice", "+94770000000", "Drop St, Galle",
                "Pickup St, Colombo", "Shoes", new BigDecimal("1.5"), "STANDARD", false, "COD",
                "ZONE_WP_COLOMBO", "ZONE_SP_GALLE", null);
    }

    private ParcelServiceClient clientAnswering(int status, String response, AtomicReference<String> captured) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/parcels", exchange -> {
            captured.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new ParcelServiceClient("http://127.0.0.1:" + server.getAddress().getPort(), SECRET);
    }
}
