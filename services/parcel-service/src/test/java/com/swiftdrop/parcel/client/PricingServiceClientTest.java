package com.swiftdrop.parcel.client;

import com.swiftdrop.parcel.exception.PricingRejectedException;
import com.swiftdrop.parcel.exception.PricingUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** D15: pricing-service refusing the input is a client error (400), only outages are 503. */
class PricingServiceClientTest {

    private static final String URL = "http://pricing.test/api/v1/pricing/estimate";

    private PricingServiceClient client(MockRestServiceServer[] serverOut) {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://pricing.test");
        serverOut[0] = MockRestServiceServer.bindTo(builder).build();
        return new PricingServiceClient(builder.build());
    }

    private BigDecimal estimate(PricingServiceClient client) {
        return client.calculateEstimate(new BigDecimal("1.5"), "ZONE_NOPE", "ZONE_WP_COLOMBO", "STANDARD");
    }

    @Test
    void returnsTheEstimate() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        PricingServiceClient client = client(server);
        server[0].expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"totalEstimatedFee\":450.00}", MediaType.APPLICATION_JSON));
        assertThat(estimate(client)).isEqualByComparingTo("450.00");
    }

    @Test
    void unknownZoneIsRejectedWithPricingsMessage() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        PricingServiceClient client = client(server);
        server[0].expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":404,\"message\":\"Zone not found: ZONE_NOPE\"}"));
        assertThatThrownBy(() -> estimate(client)).isInstanceOf(PricingRejectedException.class)
                .hasMessage("Cannot price this booking: Zone not found: ZONE_NOPE");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422})
    void invalidInputIsRejected(int status) {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        PricingServiceClient client = client(server);
        server[0].expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status)).body("not json"));
        assertThatThrownBy(() -> estimate(client)).isInstanceOf(PricingRejectedException.class)
                .hasMessage("Cannot price this booking: unknown zone or route");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 429, 500, 503})
    void credentialProblemsAndOutagesStayUnavailable(int status) {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        PricingServiceClient client = client(server);
        server[0].expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertThatThrownBy(() -> estimate(client)).isInstanceOf(PricingUnavailableException.class);
    }
}
