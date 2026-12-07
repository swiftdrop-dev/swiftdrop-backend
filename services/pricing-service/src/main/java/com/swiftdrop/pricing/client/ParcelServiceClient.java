package com.swiftdrop.pricing.client;

import com.swiftdrop.pricing.client.dto.ParcelResponseDto;
import com.swiftdrop.pricing.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

/**
 * Microservice REST Client calling parcel-service to fetch real parcel details
 * for generating official PDF receipts using the caller's authorization context.
 */
@Component
@Slf4j
public class ParcelServiceClient {

    private final RestClient restClient;

    @Autowired
    public ParcelServiceClient(@Value("${services.parcel.url:http://localhost:8082}") String parcelServiceUrl) {
        this(RestClient.builder().baseUrl(parcelServiceUrl).build());
    }

    public ParcelServiceClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public ParcelResponseDto getParcelByTrackingNumber(String trackingNumber) {
        return getParcelByTrackingNumber(trackingNumber, resolveCurrentAuthorizationHeader());
    }

    public ParcelResponseDto getParcelByTrackingNumber(String trackingNumber, String authorizationHeader) {
        String effectiveAuth = (authorizationHeader != null && !authorizationHeader.isBlank())
                ? authorizationHeader
                : resolveCurrentAuthorizationHeader();

        try {
            log.info("Calling parcel-service for tracking number: {}", trackingNumber);
            RestClient.RequestHeadersSpec<?> request = restClient.get()
                    .uri("/api/v1/parcels/{trackingNumber}", trackingNumber)
                    .accept(MediaType.APPLICATION_JSON);
            if (effectiveAuth != null && !effectiveAuth.isBlank()) {
                request = request.header(HttpHeaders.AUTHORIZATION, effectiveAuth);
            }
            return request.retrieve().body(ParcelResponseDto.class);
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResourceNotFoundException("Parcel not found: " + trackingNumber);
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden ex) {
            log.warn("parcel-service rejected authorization ({}) for tracking number {}", ex.getStatusCode(), trackingNumber);
            throw new ResponseStatusException(ex.getStatusCode(), "Not authorized to retrieve parcel details for receipt");
        } catch (RestClientException ex) {
            log.error("Failed to retrieve parcel {} from parcel-service: {}", trackingNumber, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to retrieve parcel details from parcel-service");
        }
    }

    private String resolveCurrentAuthorizationHeader() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            return request.getHeader(HttpHeaders.AUTHORIZATION);
        }
        return null;
    }
}
