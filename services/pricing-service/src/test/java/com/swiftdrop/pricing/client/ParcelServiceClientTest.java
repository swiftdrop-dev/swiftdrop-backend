package com.swiftdrop.pricing.client;

import com.swiftdrop.pricing.client.dto.ParcelResponseDto;
import com.swiftdrop.pricing.exception.ResourceNotFoundException;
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
    void getParcelByTrackingNumber_propagatesAuthorizationAndReturnsRealParcel() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-REAL-001"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-jwt-token"))
                .andRespond(withSuccess(
                        "{\"id\":\"pcl-1\",\"trackingNumber\":\"SWD-REAL-001\",\"senderId\":\"user-1\",\"senderName\":\"Real Sender\"}",
                        MediaType.APPLICATION_JSON
                ));

        ParcelResponseDto result = client.getParcelByTrackingNumber("SWD-REAL-001", "Bearer user-jwt-token");

        assertThat(result).isNotNull();
        assertThat(result.getTrackingNumber()).isEqualTo("SWD-REAL-001");
        assertThat(result.getSenderId()).isEqualTo("user-1");
        assertThat(result.getSenderName()).isEqualTo("Real Sender");
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsOnUnauthorizedInsteadOfReturningFakeDemoParcel() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-UNAUTH"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-UNAUTH", "Bearer bad-token"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsNotFoundOn404InsteadOfReturningFakeDemoParcel() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-MISSING"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-MISSING", "Bearer user-jwt"))
                .isInstanceOf(ResourceNotFoundException.class);
        server.verify();
    }

    @Test
    void getParcelByTrackingNumber_throwsServiceUnavailableOnUpstream5xx() {
        server.expect(requestTo("http://parcel-service/api/v1/parcels/SWD-ERR"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> client.getParcelByTrackingNumber("SWD-ERR", "Bearer user-jwt"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        server.verify();
    }
}
