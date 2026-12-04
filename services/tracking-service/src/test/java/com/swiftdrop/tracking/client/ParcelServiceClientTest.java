package com.swiftdrop.tracking.client;

import com.swiftdrop.tracking.client.dto.ParcelResponseDto;
import com.swiftdrop.tracking.exception.AccessDeniedException;
import com.swiftdrop.tracking.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ParcelServiceClientTest {

    private MockRestServiceServer server;
    private ParcelServiceClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://parcel-service");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new ParcelServiceClient(builder.build());
    }

    @Test
    void getParcelByTrackingNumber_propagatesAuthorizationHeaderAndReturnsParcel() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-TRK-001"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer caller-jwt"))
                .andRespond(withSuccess(
                        "{\"id\":\"pcl-1\",\"trackingNumber\":\"SWD-TRK-001\",\"senderId\":\"cust-42\"}",
                        MediaType.APPLICATION_JSON
                ));

        ParcelResponseDto result = client.getParcelByTrackingNumber("SWD-TRK-001", "Bearer caller-jwt");

        assertThat(result).isNotNull();
        assertThat(result.getSenderId()).isEqualTo("cust-42");
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsUnauthorizedOn401() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-401"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-401", "Bearer invalid"))
                .isInstanceOf(UnauthorizedException.class);
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsAccessDeniedOn403() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-403"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-403", "Bearer other-user"))
                .isInstanceOf(AccessDeniedException.class);
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsServiceUnavailableOnUpstream5xx() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-503"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-503", "Bearer caller-jwt"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_returnsNullOn404() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-404"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        ParcelResponseDto result = client.getParcelByTrackingNumber("SWD-404", "Bearer caller-jwt");
        assertThat(result).isNull();
        server.verify();
    }
}
