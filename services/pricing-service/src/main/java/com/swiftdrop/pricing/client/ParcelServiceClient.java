package com.swiftdrop.pricing.client;

import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import com.swiftdrop.pricing.client.dto.ParcelResponseDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

/** Calls parcel-service using the requesting user's JWT to enforce parcel ownership. */
@Component
@Slf4j
public class ParcelServiceClient {

    private final RestClient restClient;

    public ParcelServiceClient(@Value("${services.parcel.url:http://localhost:8082}") String parcelServiceUrl) {
        this.restClient = RestClient.builder()
                .baseUrl(parcelServiceUrl)
                .requestFactory(requestFactory())
                .build();
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    public ParcelResponseDto getParcelByTrackingNumber(String trackingNumber, String authorizationHeader) {
        try {
            log.info("Calling parcel-service for tracking number: {}", trackingNumber);
            return restClient.get()
                    .uri("/api/v1/parcels/{trackingNumber}", trackingNumber)
                    .header(HttpHeaders.AUTHORIZATION, authorizationHeader)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ParcelResponseDto.class);
        } catch (RestClientResponseException ex) {
            throw new ResponseStatusException(ex.getStatusCode(),
                    "Parcel service rejected the receipt parcel lookup", ex);
        } catch (RestClientException ex) {
            log.error("parcel-service unavailable while retrieving receipt details for {}", trackingNumber, ex);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Unable to retrieve parcel details for receipt", ex);
        }
    }
}
