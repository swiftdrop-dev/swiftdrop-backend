package com.swiftdrop.tracking.client;

import com.swiftdrop.tracking.client.dto.ParcelResponseDto;
import com.swiftdrop.tracking.exception.AccessDeniedException;
import com.swiftdrop.tracking.exception.UnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

@Component
public class ParcelServiceClient {

    private static final Logger log = LoggerFactory.getLogger(ParcelServiceClient.class);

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
            RestClient.RequestHeadersSpec<?> request = restClient.get()
                    .uri("/api/v1/parcels/{trackingNumber}", trackingNumber)
                    .accept(MediaType.APPLICATION_JSON);
            if (effectiveAuth != null && !effectiveAuth.isBlank()) {
                request = request.header(HttpHeaders.AUTHORIZATION, effectiveAuth);
            }
            return request.retrieve().body(ParcelResponseDto.class);
        } catch (HttpClientErrorException.NotFound ex) {
            return null;
        } catch (HttpClientErrorException.Unauthorized ex) {
            log.warn("parcel-service returned 401 for tracking lookup [{}]", trackingNumber);
            throw new UnauthorizedException("Authorization rejected by parcel-service");
        } catch (HttpClientErrorException.Forbidden ex) {
            log.warn("parcel-service returned 403 for tracking lookup [{}]", trackingNumber);
            throw new AccessDeniedException("Access denied by parcel-service for tracking lookup");
        } catch (RestClientException ex) {
            log.error("Failed to retrieve parcel [{}] from parcel-service: {}", trackingNumber, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to verify parcel ownership with parcel-service");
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
