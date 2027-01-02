package com.swiftdrop.merchant.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import com.swiftdrop.merchant.exception.UpstreamServiceException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;

@Component
public class ParcelServiceClient {

    private static final Logger log = LoggerFactory.getLogger(ParcelServiceClient.class);

    private final RestClient restClient;
    private final String parcelServiceUrl;
    private final String jwtSecret;

    public ParcelServiceClient(
            @Value("${services.parcel.url:http://localhost:8082}") String parcelServiceUrl,
            @Value("${merchant.security.jwt-secret:${jwt.secret:${JWT_SECRET}}}") String jwtSecret) {
        this.parcelServiceUrl = parcelServiceUrl;
        this.jwtSecret = jwtSecret != null && !jwtSecret.isBlank() ? jwtSecret : "";
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(3).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        this.restClient = RestClient.builder()
                .baseUrl(parcelServiceUrl)
                .requestFactory(factory)
                .build();
    }

    private String generateServiceToken(String senderId) {
        Instant now = Instant.now();
        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        return Jwts.builder()
                .subject(senderId != null ? senderId : UUID.randomUUID().toString())
                .claim("userId", senderId)
                .claim("email", "merchant-service@swiftdrop.internal")
                // A service role, not "merchant": parcel-service only lets customers and merchant-service book (D16).
                .claim("role", "merchant_service")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(300)))
                .signWith(key)
                .compact();
    }

    public record BookParcelResult(String parcelId, String trackingNumber, String status, BigDecimal totalFee) {
        public BookParcelResult(String parcelId, String trackingNumber, String status) {
            this(parcelId, trackingNumber, status, null);
        }
    }

    /**
     * Books the parcel in parcel-service, which prices it with pricing-service. Fails instead of
     * inventing a parcel: an order must never point at a tracking number that does not exist.
     */
    public BookParcelResult bookParcel(
            String senderId,
            String recipientName,
            String recipientPhone,
            String recipientAddress,
            String pickupAddress,
            String description,
            BigDecimal weightKg,
            String parcelSize,
            Boolean fragile,
            String paymentMethod,
            String fromZoneCode,
            String toZoneCode,
            String recipientEmail,
            GeoPoint pickupPoint,
            GeoPoint deliveryPoint,
            BigDecimal codAmount
    ) {
        Map<String, Object> request = new HashMap<>();
        // D13: pins only when the merchant gave them; never geocoded from the address text.
        if (pickupPoint != null) {
            request.put("pickupLatitude", pickupPoint.latitude());
            request.put("pickupLongitude", pickupPoint.longitude());
        }
        if (deliveryPoint != null) {
            request.put("deliveryLatitude", deliveryPoint.latitude());
            request.put("deliveryLongitude", deliveryPoint.longitude());
        }
        request.put("recipientName", recipientName);
        request.put("recipientPhone", recipientPhone);
        request.put("recipientAddress", recipientAddress);
        request.put("pickupAddress", pickupAddress);
        request.put("description", description != null ? description : "Merchant delivery order");
        request.put("weightKg", weightKg);
        request.put("parcelSize", parcelSize != null ? parcelSize : "STANDARD");
        request.put("fragile", fragile != null ? fragile : false);
        request.put("paymentMethod", paymentMethod != null ? paymentMethod : "COD");
        if (codAmount != null) {
            request.put("codAmount", codAmount);
        }
        request.put("fromZoneCode", fromZoneCode);
        request.put("toZoneCode", toZoneCode);
        if (recipientEmail != null && !recipientEmail.isBlank()) {
            request.put("recipientEmail", recipientEmail);
        }

        Map<?, ?> response;
        try {
            response = restClient.post()
                    .uri("/api/v1/parcels")
                    .header("Authorization", "Bearer " + generateServiceToken(senderId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException rejected) {
            String reason = errorMessage(rejected);
            log.warn("Parcel service rejected merchant booking: HTTP {}", rejected.getStatusCode().value());
            throw new IllegalArgumentException("Parcel booking was rejected: " + reason);
        } catch (RestClientException unavailable) {
            log.warn("Parcel service booking call failed: {}", unavailable.getClass().getSimpleName());
            throw new UpstreamServiceException("Parcel service is unavailable; the order was not created");
        }
        if (response == null || response.get("id") == null || response.get("trackingNumber") == null) {
            throw new UpstreamServiceException("Parcel service returned an incomplete booking; the order was not created");
        }
        Object fee = response.get("totalFee");
        Object status = response.get("status");
        return new BookParcelResult(
                response.get("id").toString(),
                response.get("trackingNumber").toString(),
                status != null ? status.toString() : "CREATED",
                fee != null ? new BigDecimal(fee.toString()) : null);
    }

    private static String errorMessage(HttpClientErrorException rejected) {
        try {
            Map<?, ?> body = rejected.getResponseBodyAs(Map.class);
            if (body != null && body.get("message") instanceof String message && !message.isBlank()) {
                return message;
            }
        } catch (RuntimeException ignored) {
            // fall through to the status text
        }
        return rejected.getStatusText();
    }
}
