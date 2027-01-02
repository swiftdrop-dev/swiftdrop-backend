package com.swiftdrop.parcel.client;

import com.swiftdrop.parcel.exception.PricingRejectedException;
import com.swiftdrop.parcel.exception.PricingUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

@Component
public class PricingServiceClient {

    private static final Logger log = LoggerFactory.getLogger(PricingServiceClient.class);

    private final RestClient restClient;

    @Autowired
    public PricingServiceClient(@Value("${services.pricing.url:http://localhost:8083}") String pricingServiceUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(3).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        this.restClient = RestClient.builder()
                .baseUrl(pricingServiceUrl)
                .requestFactory(factory)
                .build();
    }

    PricingServiceClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public BigDecimal calculateEstimate(BigDecimal weightKg, String fromZoneCode, String toZoneCode, String deliveryType) {
        try {
            Map<String, Object> request = Map.of(
                    "weightKg", weightKg,
                    "fromZoneCode", fromZoneCode,
                    "toZoneCode", toZoneCode,
                    "deliveryType", deliveryType == null || deliveryType.isBlank() ? "STANDARD" : deliveryType
            );
            Map<?, ?> response = restClient.post()
                    .uri("/api/v1/pricing/estimate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(Map.class);
            if (response != null && response.get("totalEstimatedFee") != null) {
                return new BigDecimal(response.get("totalEstimatedFee").toString());
            }
            throw new PricingUnavailableException("Pricing service returned an empty estimate");
        } catch (PricingUnavailableException exception) {
            throw exception;
        } catch (HttpClientErrorException exception) {
            int status = exception.getStatusCode().value();
            if (status == 400 || status == 404 || status == 422) {
                // D15: an unknown zone or unpriced route is the caller's mistake, not an outage.
                throw new PricingRejectedException(rejectionMessage(exception));
            }
            // 401/403/429 and others: our service credential or pricing-service is at fault.
            log.warn("Pricing service refused the estimate request: HTTP {}", status);
            throw new PricingUnavailableException("Pricing service is unavailable");
        } catch (RuntimeException exception) {
            log.warn("Pricing service estimate failed: {}", exception.getMessage());
            throw new PricingUnavailableException("Pricing service is unavailable");
        }
    }

    /** pricing-service's own message (for example "Zone not found: ZONE_X"), bounded; a generic one otherwise. */
    private static String rejectionMessage(HttpClientErrorException exception) {
        try {
            Map<?, ?> body = exception.getResponseBodyAs(Map.class);
            Object message = body == null ? null : body.get("message");
            if (message instanceof String text && !text.isBlank()) {
                String clean = text.replaceAll("[\\r\\n\\t]", " ").trim();
                return "Cannot price this booking: " + (clean.length() > 200 ? clean.substring(0, 200) : clean);
            }
        } catch (RuntimeException ignored) {
            // not JSON: fall through
        }
        return "Cannot price this booking: unknown zone or route";
    }
}
