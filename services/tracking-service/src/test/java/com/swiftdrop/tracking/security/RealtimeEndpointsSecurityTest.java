package com.swiftdrop.tracking.security;

import com.swiftdrop.tracking.dto.response.CourierLocationUpdateResponse;
import com.swiftdrop.tracking.dto.response.CustomerTrackingResponse;
import com.swiftdrop.tracking.dto.response.LiveTrackingSnapshot;
import com.swiftdrop.tracking.dto.response.PublicTrackingResponse;
import com.swiftdrop.tracking.exception.AccessDeniedException;
import com.swiftdrop.tracking.exception.LocationRateLimitedException;
import com.swiftdrop.tracking.realtime.CourierLocationView;
import com.swiftdrop.tracking.service.CourierLocationService;
import com.swiftdrop.tracking.service.LiveTrackingService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class RealtimeEndpointsSecurityTest {

    private static final String TEST_SECRET = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8));

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private LiveTrackingService liveTrackingService;

    @MockBean
    private CourierLocationService courierLocationService;

    private static String token(String role, String userId) {
        return "Bearer " + Jwts.builder()
                .subject(userId)
                .claim("userId", userId)
                .claim("email", role + "@swiftdrop.lk")
                .claim("role", role)
                .issuedAt(Date.from(Instant.now().minus(1, ChronoUnit.MINUTES)))
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(KEY)
                .compact();
    }

    private static String locationJson(double latitude) {
        return """
                {"latitude": %s, "longitude": 79.861244, "accuracyMeters": 10, "recordedAt": "%s"}
                """.formatted(latitude, Instant.now());
    }

    @Test
    @DisplayName("Owner stream without a token is rejected with 401")
    void ownerStreamRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/tracking/TRK-1/stream").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized());
        verify(liveTrackingService, never()).ownerSnapshot(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Owner stream for someone else's parcel is rejected with 403")
    void ownerStreamEnforcesOwnership() throws Exception {
        when(liveTrackingService.ownerSnapshot(eq("TRK-1"), anyString(), anyString()))
                .thenThrow(new AccessDeniedException("not yours"));

        mockMvc.perform(get("/api/v1/tracking/TRK-1/stream")
                        .header("Authorization", token("customer", UUID.randomUUID().toString()))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Owner stream opens and starts with a snapshot including the courier location")
    void ownerStreamStartsWithSnapshot() throws Exception {
        String userId = UUID.randomUUID().toString();
        CustomerTrackingResponse tracking = new CustomerTrackingResponse("TRK-1", "parcel-1", "out_for_delivery",
                Instant.now(), List.of());
        when(liveTrackingService.ownerSnapshot("TRK-1", userId, "ROLE_CUSTOMER"))
                .thenReturn(new LiveTrackingSnapshot(tracking, true,
                        new CourierLocationView(6.9, 79.8, 10.0, null, null, Instant.now())));

        MvcResult result = mockMvc.perform(get("/api/v1/tracking/TRK-1/stream")
                        .header("Authorization", token("customer", userId))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(body).contains("event:snapshot").contains("\"locationSharingActive\":true").contains("\"latitude\":6.9");
    }

    @Test
    @DisplayName("Public stream needs no token and carries only the public snapshot")
    void publicStreamIsAnonymous() throws Exception {
        when(liveTrackingService.publicSnapshot("TRK-1"))
                .thenReturn(new PublicTrackingResponse("TRK-1", "in_transit", Instant.now(), List.of()));

        MvcResult result = mockMvc.perform(get("/api/v1/tracking/public/TRK-1/stream").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("event:snapshot").doesNotContain("latitude");
    }

    @Test
    @DisplayName("Only couriers may publish a location")
    void locationRequiresCourierRole() throws Exception {
        mockMvc.perform(post("/api/v1/tracking/couriers/me/location")
                        .header("Authorization", token("customer", UUID.randomUUID().toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(locationJson(6.9)))
                .andExpect(status().isForbidden());
        verify(courierLocationService, never()).recordLocation(anyString(), any());
    }

    @Test
    @DisplayName("Courier location is accepted (202) and attributed to the JWT identity")
    void courierLocationAccepted() throws Exception {
        String courierId = UUID.randomUUID().toString();
        when(courierLocationService.recordLocation(eq(courierId), any()))
                .thenReturn(new CourierLocationUpdateResponse(true, 1));

        mockMvc.perform(post("/api/v1/tracking/couriers/me/location")
                        .header("Authorization", token("courier", courierId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(locationJson(6.9)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.stored").value(true))
                .andExpect(jsonPath("$.sharedWithParcels").value(1));
    }

    @Test
    @DisplayName("Out-of-range coordinates are rejected with 400")
    void invalidCoordinatesRejected() throws Exception {
        mockMvc.perform(post("/api/v1/tracking/couriers/me/location")
                        .header("Authorization", token("courier", UUID.randomUUID().toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(locationJson(91.0)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Rate-limited updates return 429 with Retry-After")
    void rateLimitedLocation() throws Exception {
        when(courierLocationService.recordLocation(anyString(), any())).thenThrow(new LocationRateLimitedException(2));

        mockMvc.perform(post("/api/v1/tracking/couriers/me/location")
                        .header("Authorization", token("courier", UUID.randomUUID().toString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(locationJson(6.9)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "2"));
    }
}
