package com.swiftdrop.dispatch.client;

import com.swiftdrop.dispatch.exception.CourierDirectoryUnavailableException;
import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

@Component
public class CourierDirectoryClient {

    public static final String SERVICE_TOKEN_HEADER = "X-Dispatch-Service-Token";

    private final RestClient restClient;
    private final String serviceToken;

    @Autowired
    public CourierDirectoryClient(
            @Value("${services.courier-service.url:http://localhost:8086}") String courierServiceUrl,
            @Value("${dispatch.service-auth.token:}") String serviceToken) {
        this(buildClient(courierServiceUrl), serviceToken);
    }

    CourierDirectoryClient(RestClient restClient, String serviceToken) {
        this.restClient = restClient;
        this.serviceToken = serviceToken == null ? "" : serviceToken;
    }

    private static RestClient buildClient(String courierServiceUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(3).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        return RestClient.builder()
                .baseUrl(courierServiceUrl)
                .requestFactory(factory)
                .build();
    }

    /**
     * Confirms the courier exists, is available and is linked to an Auth user.
     * {@code courierId} may be the directory id or the user id; callers must store
     * {@link CourierSnapshot#userId()}.
     */
    public CourierSnapshot requireEligible(String courierId) {
        String requestedId = requireCourierId(courierId);
        CourierSnapshot snapshot = fetch("/api/v1/couriers/{id}", true, CourierSnapshot.class, requestedId);
        if (snapshot == null || !snapshot.matches(requestedId) || !snapshot.isLinkedToUser()
                || !Boolean.TRUE.equals(snapshot.available())) {
            throw new InvalidDispatchStateException("Courier is not eligible for assignment");
        }
        return snapshot;
    }

    /**
     * The courier when they are on duty (available and linked to an Auth user); empty when off duty or unknown.
     * Usable without a calling user (service credential), e.g. from a message listener.
     */
    public java.util.Optional<CourierSnapshot> findOnDuty(String courierId) {
        String requestedId = requireCourierId(courierId);
        CourierSnapshot snapshot = fetch("/api/v1/couriers/{id}", true, CourierSnapshot.class, requestedId);
        if (snapshot == null || !snapshot.matches(requestedId) || !snapshot.isLinkedToUser()
                || !Boolean.TRUE.equals(snapshot.available())) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(snapshot);
    }

    /**
     * The full courier directory, read with the calling dispatcher's token. The service credential
     * is deliberately not allowed to list the fleet. Entries without a linked user cannot be dispatched to.
     */
    public List<CourierSnapshot> listCouriers() {
        CourierSnapshot[] couriers = fetch("/api/v1/couriers", false, CourierSnapshot[].class);
        return couriers == null ? List.of() : Arrays.asList(couriers);
    }

    private <T> T fetch(String path, boolean allowServiceCredential, Class<T> type, Object... uriVariables) {
        String userAuthorization = currentUserAuthorization();
        boolean useServiceCredential = userAuthorization == null;
        if (useServiceCredential && (!allowServiceCredential || serviceToken.isBlank())) {
            throw new CourierDirectoryUnavailableException("Courier directory is unavailable");
        }
        try {
            var request = restClient.get().uri(path, uriVariables);
            if (useServiceCredential) {
                request = request.header(SERVICE_TOKEN_HEADER, serviceToken);
            } else {
                request = request.header(HttpHeaders.AUTHORIZATION, userAuthorization);
            }
            return request.retrieve().body(type);
        } catch (HttpClientErrorException.NotFound exception) {
            return null;
        } catch (RestClientException exception) {
            throw new CourierDirectoryUnavailableException("Courier directory is unavailable");
        }
    }

    private String currentUserAuthorization() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        String authorization = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        return authorization;
    }

    private String requireCourierId(String courierId) {
        if (courierId == null) {
            throw new InvalidDispatchStateException("Courier is not eligible for assignment");
        }
        String trimmed = courierId.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64 || !trimmed.equals(courierId)) {
            throw new InvalidDispatchStateException("Courier is not eligible for assignment");
        }
        return trimmed;
    }
}
