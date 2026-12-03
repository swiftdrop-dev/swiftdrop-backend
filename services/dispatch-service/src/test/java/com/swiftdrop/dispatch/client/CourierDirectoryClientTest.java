package com.swiftdrop.dispatch.client;

import com.swiftdrop.dispatch.exception.CourierDirectoryUnavailableException;
import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

class CourierDirectoryClientTest {

    private static final String COURIER = "http://courier.test/api/v1/couriers/cou_001";
    private static final String USER = "42c7e74e-3bf3-45fb-8423-6818000b32bf";

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void scheduledCallUsesTheServiceCredential() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER))
                .andExpect(header(CourierDirectoryClient.SERVICE_TOKEN_HEADER, "test-dispatch-service-credential"))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess("{\"id\":\"cou_001\",\"userId\":\"" + USER + "\",\"available\":true}", MediaType.APPLICATION_JSON));

        CourierSnapshot snapshot = new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential")
                .requireEligible("cou_001");

        assertThat(snapshot.id()).isEqualTo("cou_001");
        assertThat(snapshot.available()).isTrue();
        server.verify();
    }

    @Test
    void missingServiceCredentialFailsBeforeCallingTheDirectory() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), " ").requireEligible("cou_001"))
                .isInstanceOf(CourierDirectoryUnavailableException.class);
        server.verify();
    }

    @Test
    void invalidServiceCredentialLeavesTheCallerWithAnUnavailableDirectory() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER))
                .andRespond(withStatus(UNAUTHORIZED));

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "wrong-credential").requireEligible("cou_001"))
                .isInstanceOf(CourierDirectoryUnavailableException.class);
        server.verify();
    }

    @Test
    void dispatcherCallForwardsTheUserTokenAndDoesNotSendTheServiceCredential() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer dispatcher-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        server.expect(requestTo(COURIER))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer dispatcher-token"))
                .andExpect(headerDoesNotExist(CourierDirectoryClient.SERVICE_TOKEN_HEADER))
                .andRespond(withSuccess("{\"id\":\"cou_001\",\"userId\":\"" + USER + "\",\"available\":true}", MediaType.APPLICATION_JSON));

        new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").requireEligible("cou_001");
        server.verify();
    }

    @Test
    void unavailableCourierIsRejected() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER))
                .andRespond(withSuccess("{\"id\":\"cou_001\",\"userId\":\"" + USER + "\",\"available\":false}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").requireEligible("cou_001"))
                .isInstanceOf(InvalidDispatchStateException.class);
        server.verify();
    }

    @Test
    void mismatchedCourierIdIsRejected() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER))
                .andRespond(withSuccess("{\"id\":\"cou_other\",\"userId\":\"99999999-9999-4999-8999-999999999999\",\"available\":true}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").requireEligible("cou_001"))
                .isInstanceOf(InvalidDispatchStateException.class);
        server.verify();
    }

    @Test
    void missingCourierIsRejected() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER)).andRespond(withStatus(NOT_FOUND));

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").requireEligible("cou_001"))
                .isInstanceOf(InvalidDispatchStateException.class);
        server.verify();
    }

    @Test
    void courierCanBeNamedByAuthUserIdAndExposesItForStorage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://courier.test/api/v1/couriers/" + USER))
                .andRespond(withSuccess("{\"id\":\"cou_001\",\"userId\":\"" + USER
                        + "\",\"available\":true,\"vehicleType\":\"THREE_WHEEL\"}", MediaType.APPLICATION_JSON));

        CourierSnapshot snapshot = new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential")
                .requireEligible(USER);

        assertThat(snapshot.userId()).isEqualTo(USER);
        assertThat(snapshot.vehicleType()).isEqualTo("THREE_WHEEL");
        server.verify();
    }

    @Test
    void courierWithoutLinkedUserCannotBeDispatched() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(COURIER))
                .andRespond(withSuccess("{\"id\":\"cou_001\",\"available\":true}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").requireEligible("cou_001"))
                .isInstanceOf(InvalidDispatchStateException.class);
        server.verify();
    }

    @Test
    void listsTheDirectoryWithTheDispatchersToken() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer dispatcher-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        server.expect(requestTo("http://courier.test/api/v1/couriers"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer dispatcher-token"))
                .andExpect(headerDoesNotExist(CourierDirectoryClient.SERVICE_TOKEN_HEADER))
                .andRespond(withSuccess("[{\"id\":\"cou_001\",\"userId\":\"" + USER
                        + "\",\"available\":true,\"name\":\"Nimal\",\"rating\":4.92}]", MediaType.APPLICATION_JSON));

        var couriers = new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").listCouriers();

        assertThat(couriers).singleElement().satisfies(courier -> {
            assertThat(courier.userId()).isEqualTo(USER);
            assertThat(courier.name()).isEqualTo("Nimal");
            assertThat(courier.rating()).isEqualTo(4.92);
        });
        server.verify();
    }

    @Test
    void serviceCredentialIsNotUsedToListTheFleet() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://courier.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        assertThatThrownBy(() -> new CourierDirectoryClient(builder.build(), "test-dispatch-service-credential").listCouriers())
                .isInstanceOf(CourierDirectoryUnavailableException.class);
        server.verify();
    }
}
