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
    void mapsDistrictsToPricingZonesAndRefusesUnknownOnes() {
        assertThat(ServiceZones.codeFor("deliveryAddress", "Gampaha")).isEqualTo("ZONE_WP_SUBURB");
        assertThat(ServiceZones.codeFor("deliveryAddress", " kandy ")).isEqualTo("ZONE_CP_KANDY");
        assertThat(ServiceZones.codeFor("deliveryAddress", "Matara")).isEqualTo("ZONE_SP_GALLE");
        // D20: an unknown or missing district is refused, never priced as Colombo.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ServiceZones.codeFor("deliveryAddress", "Narnia"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("deliveryAddress.district 'Narnia' is not a Sri Lankan district");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ServiceZones.codeFor("pickupAddress", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pickupAddress.district is required");
    }

    @Test
    void recipientEmailAndMapPinsAreForwardedOnlyWhenGiven() throws Exception {
        AtomicReference<String> captured = new AtomicReference<>();
        ParcelServiceClient client = clientAnswering(201,
                "{\"id\":\"prc_1\",\"trackingNumber\":\"SWF-2026-1\",\"status\":\"CREATED\",\"totalFee\":450}", captured);
        client.bookParcel("42c7e74e-3bf3-45fb-8423-6818000b32bf", "Alice", "+94770000000", "Drop St, Galle",
                "Pickup St, Colombo", "Shoes", new BigDecimal("1.5"), "STANDARD", false, "COD",
                "ZONE_WP_COLOMBO", "ZONE_SP_GALLE", "alice@example.test",
                new GeoPoint(new BigDecimal("6.9022"), new BigDecimal("79.8612")), null, new BigDecimal("2500.00"));
        assertThat(captured.get()).contains("\"recipientEmail\":\"alice@example.test\"")
                .contains("\"codAmount\":2500.00").contains("\"pickupLatitude\":6.9022").contains("\"pickupLongitude\":79.8612")
                .doesNotContain("deliveryLatitude");
        book(client);
        assertThat(captured.get()).doesNotContain("recipientEmail").doesNotContain("Latitude").doesNotContain("codAmount");
    }

    @Test
    void bookingUsesTheMerchantServiceRoleNotTheMerchantRole() throws Exception {
        AtomicReference<String> auth = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/parcels", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = "{\"id\":\"prc_1\",\"trackingNumber\":\"SWF-2026-1\",\"status\":\"CREATED\",\"totalFee\":450}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        book(new ParcelServiceClient("http://127.0.0.1:" + server.getAddress().getPort(), SECRET));

        var claims = io.jsonwebtoken.Jwts.parser()
                .verifyWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .build().parseSignedClaims(auth.get().substring("Bearer ".length())).getPayload();
        // D16: parcel-service lets only customers and merchant-service book; "merchant" would now be refused.
        assertThat(claims.get("role", String.class)).isEqualTo("merchant_service");
        assertThat(claims.getSubject()).isEqualTo("42c7e74e-3bf3-45fb-8423-6818000b32bf");
    }

    private static ParcelServiceClient.BookParcelResult book(ParcelServiceClient client) {
        return client.bookParcel("42c7e74e-3bf3-45fb-8423-6818000b32bf", "Alice", "+94770000000", "Drop St, Galle",
                "Pickup St, Colombo", "Shoes", new BigDecimal("1.5"), "STANDARD", false, "COD",
                "ZONE_WP_COLOMBO", "ZONE_SP_GALLE", null, null, null, null);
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
