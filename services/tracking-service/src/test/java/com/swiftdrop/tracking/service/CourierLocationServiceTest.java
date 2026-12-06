package com.swiftdrop.tracking.service;

import com.swiftdrop.tracking.dto.request.CourierLocationUpdateRequest;
import com.swiftdrop.tracking.dto.response.CourierLocationUpdateResponse;
import com.swiftdrop.tracking.entity.CourierLocation;
import com.swiftdrop.tracking.entity.ParcelTrackingState;
import com.swiftdrop.tracking.exception.InvalidLocationException;
import com.swiftdrop.tracking.exception.LocationRateLimitedException;
import com.swiftdrop.tracking.realtime.CourierLocationMessage;
import com.swiftdrop.tracking.realtime.CourierLocationView;
import com.swiftdrop.tracking.realtime.RealtimePublisher;
import com.swiftdrop.tracking.repository.CourierLocationRepository;
import com.swiftdrop.tracking.repository.ParcelTrackingStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CourierLocationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");
    private static final String COURIER = "courier-1";

    @Mock
    private CourierLocationRepository locationRepository;
    @Mock
    private ParcelTrackingStateRepository stateRepository;
    @Mock
    private RealtimePublisher realtimePublisher;

    private CourierLocationService service;

    @BeforeEach
    void setUp() {
        service = new CourierLocationService(locationRepository, stateRepository, realtimePublisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static CourierLocationUpdateRequest fix(Instant recordedAt) {
        return new CourierLocationUpdateRequest(6.927079, 79.861244, 12.0, 90.0, 8.5, recordedAt);
    }

    private static ParcelTrackingState parcel(String trackingNumber, String status, String courierId) {
        ParcelTrackingState state = new ParcelTrackingState(trackingNumber, "p-" + trackingNumber);
        state.setStatus(status);
        state.setCourierId(courierId);
        return state;
    }

    @Test
    @DisplayName("Stores the fix and broadcasts it to every parcel the courier is carrying")
    void storesAndBroadcastsForActiveParcels() {
        when(stateRepository.findByCourierIdAndStatusIn(eq(COURIER), any()))
                .thenReturn(List.of(parcel("TRK-1", "out_for_delivery", COURIER), parcel("TRK-2", "in_transit", COURIER)));
        when(locationRepository.findById(COURIER)).thenReturn(Optional.empty());

        CourierLocationUpdateResponse response = service.recordLocation(COURIER, fix(NOW.minusSeconds(1)));

        assertThat(response).isEqualTo(new CourierLocationUpdateResponse(true, 2));
        ArgumentCaptor<CourierLocation> saved = ArgumentCaptor.forClass(CourierLocation.class);
        verify(locationRepository).save(saved.capture());
        assertThat(saved.getValue().getLatitude()).isEqualByComparingTo(new BigDecimal("6.927079"));
        ArgumentCaptor<CourierLocationMessage> message = ArgumentCaptor.forClass(CourierLocationMessage.class);
        verify(realtimePublisher).publishLocationAfterCommit(message.capture());
        assertThat(message.getValue().trackingNumbers()).containsExactly("TRK-1", "TRK-2");
        assertThat(message.getValue().location().recordedAt()).isEqualTo(NOW.minusSeconds(1));
        verify(realtimePublisher).publishDispatchLocationAfterCommit(eq(COURIER), eq(message.getValue().location()));
    }

    @Test
    @DisplayName("Without an active delivery nothing is stored or shown to customers; the fix goes to dispatch only (D13)")
    void idleFixGoesToDispatchOnly() {
        when(stateRepository.findByCourierIdAndStatusIn(eq(COURIER), any())).thenReturn(List.of());

        CourierLocationUpdateResponse response = service.recordLocation(COURIER, fix(NOW));

        assertThat(response).isEqualTo(new CourierLocationUpdateResponse(false, 0));
        verify(locationRepository, never()).save(any());
        verify(realtimePublisher, never()).publishLocationAfterCommit(any());
        verify(realtimePublisher, never()).publishDispatchLocationAfterCommit(any(), any());
        verify(realtimePublisher).publishDispatchLocationAfterCommit(eq(COURIER), anyDouble(), anyDouble(), eq(NOW));
    }

    @Test
    @DisplayName("A fix older than the stored one is ignored")
    void outOfOrderFixIgnored() {
        CourierLocation stored = new CourierLocation(COURIER);
        stored.update(BigDecimal.ONE, BigDecimal.ONE, null, null, null, NOW.minusSeconds(5), NOW.minusSeconds(5));
        when(stateRepository.findByCourierIdAndStatusIn(eq(COURIER), any()))
                .thenReturn(List.of(parcel("TRK-1", "picked_up", COURIER)));
        when(locationRepository.findById(COURIER)).thenReturn(Optional.of(stored));

        CourierLocationUpdateResponse response = service.recordLocation(COURIER, fix(NOW.minusSeconds(10)));

        assertThat(response.stored()).isFalse();
        verify(locationRepository, never()).save(any());
    }

    @Test
    @DisplayName("Fixes from the future or older than 2 minutes are rejected as invalid")
    void rejectsImplausibleTimestamps() {
        assertThatThrownBy(() -> service.recordLocation(COURIER, fix(NOW.plusSeconds(31))))
                .isInstanceOf(InvalidLocationException.class);
        assertThatThrownBy(() -> service.recordLocation(COURIER, fix(NOW.minusSeconds(121))))
                .isInstanceOf(InvalidLocationException.class);
        verify(stateRepository, never()).findByCourierIdAndStatusIn(anyString(), any());
    }

    @Test
    @DisplayName("A second fix inside the minimum interval is rate limited with a retry hint")
    void rateLimitsBursts() {
        when(stateRepository.findByCourierIdAndStatusIn(eq(COURIER), any())).thenReturn(List.of());
        service.recordLocation(COURIER, fix(NOW));

        assertThatThrownBy(() -> service.recordLocation(COURIER, fix(NOW)))
                .isInstanceOfSatisfying(LocationRateLimitedException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isBetween(1L, 3L));
        // Other couriers are unaffected.
        service.recordLocation("courier-2", fix(NOW));
    }

    @Test
    @DisplayName("Shareable location requires a sharing status, the parcel's own courier, and a recent fix")
    void shareableLocationRules() {
        CourierLocation recent = new CourierLocation(COURIER);
        recent.update(BigDecimal.ONE, BigDecimal.TEN, null, null, null, NOW.minusSeconds(30), NOW);
        when(locationRepository.findById(COURIER)).thenReturn(Optional.of(recent));

        Optional<CourierLocationView> shared = service.findShareableLocation(parcel("TRK-1", "out_for_delivery", COURIER));
        assertThat(shared).isPresent();
        assertThat(shared.get().longitude()).isEqualTo(10.0);

        assertThat(service.findShareableLocation(parcel("TRK-1", "assigned", COURIER))).isEmpty();
        assertThat(service.findShareableLocation(parcel("TRK-1", "delivered", COURIER))).isEmpty();
        assertThat(service.findShareableLocation(null)).isEmpty();

        CourierLocation stale = new CourierLocation(COURIER);
        stale.update(BigDecimal.ONE, BigDecimal.TEN, null, null, null, NOW.minusSeconds(11 * 60), NOW);
        when(locationRepository.findById(COURIER)).thenReturn(Optional.of(stale));
        assertThat(service.findShareableLocation(parcel("TRK-1", "in_transit", COURIER))).isEmpty();
    }
}
