package com.swiftdrop.tracking.service;

import com.swiftdrop.tracking.entity.ParcelTrackingState;
import com.swiftdrop.tracking.entity.TrackingEvent;
import com.swiftdrop.tracking.realtime.RealtimePublisher;
import com.swiftdrop.tracking.realtime.TrackingStatusMessage;
import com.swiftdrop.tracking.repository.CourierLocationRepository;
import com.swiftdrop.tracking.repository.ParcelTrackingStateRepository;
import com.swiftdrop.tracking.repository.TrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TrackingStateServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-03T09:00:00Z");

    @Mock
    private TrackingEventRepository eventRepository;
    @Mock
    private ParcelTrackingStateRepository stateRepository;
    @Mock
    private CourierLocationRepository locationRepository;
    @Mock
    private RealtimePublisher realtimePublisher;

    private TrackingStateService service;
    private final List<TrackingEvent> log = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new TrackingStateService(eventRepository, stateRepository, locationRepository,
                new TrackingQueryService(eventRepository), realtimePublisher,
                Clock.fixed(T0.plusSeconds(3600), ZoneOffset.UTC));
        when(eventRepository.findByTrackingNumberOrderByTimestampAscCreatedAtAsc("TRK-1")).thenReturn(log);
    }

    private TrackingEvent record(String status, String courierId, int minutes) {
        TrackingEvent event = new TrackingEvent("evt-" + log.size(), "TRK-1", "parcel-1", "PARCEL_" + status.toUpperCase(),
                status, "Title " + status, "Desc", "Colombo", courierId, "customer-1", T0.plusSeconds(minutes * 60L));
        log.add(event);
        return event;
    }

    @Test
    @DisplayName("Projection follows the effective status, recovers the courier from the log, and announces the change")
    void projectsEffectiveStateAndPublishes() {
        when(stateRepository.findById("TRK-1")).thenReturn(Optional.empty());
        record("pending", null, 0);
        record("assigned", "courier-1", 5);
        TrackingEvent pickedUp = record("picked_up", null, 10);

        ParcelTrackingState state = service.onEventRecorded(pickedUp);

        assertThat(state.getStatus()).isEqualTo("picked_up");
        assertThat(state.getCustomerId()).isEqualTo("customer-1");
        assertThat(state.getCourierId()).isEqualTo("courier-1"); // recovered from the earlier assignment event
        assertThat(state.isSharingLocation()).isTrue();
        verify(stateRepository).save(state);
        ArgumentCaptor<TrackingStatusMessage> message = ArgumentCaptor.forClass(TrackingStatusMessage.class);
        verify(realtimePublisher).publishStatusAfterCommit(message.capture());
        assertThat(message.getValue().trackingNumber()).isEqualTo("TRK-1");
        assertThat(message.getValue().status()).isEqualTo("picked_up");
        assertThat(message.getValue().item().title()).isEqualTo("Title picked_up");
    }

    @Test
    @DisplayName("A late event from an earlier phase does not regress the projected status")
    void lateEventDoesNotRegress() {
        ParcelTrackingState existing = new ParcelTrackingState("TRK-1", "parcel-1");
        existing.setCourierId("courier-1");
        when(stateRepository.findById("TRK-1")).thenReturn(Optional.of(existing));
        record("out_for_delivery", "courier-1", 20);
        TrackingEvent late = record("assigned", "courier-1", 5);

        ParcelTrackingState state = service.onEventRecorded(late);

        assertThat(state.getStatus()).isEqualTo("out_for_delivery");
        assertThat(state.isSharingLocation()).isTrue();
    }

    @Test
    @DisplayName("On delivery the courier's last-known location is purged when they carry nothing else")
    void purgesLocationWhenCourierIdle() {
        ParcelTrackingState existing = new ParcelTrackingState("TRK-1", "parcel-1");
        existing.setCourierId("courier-1");
        when(stateRepository.findById("TRK-1")).thenReturn(Optional.of(existing));
        when(stateRepository.existsByCourierIdAndStatusIn(eq("courier-1"), any())).thenReturn(false);
        when(locationRepository.existsById("courier-1")).thenReturn(true);
        record("out_for_delivery", "courier-1", 20);
        TrackingEvent delivered = record("delivered", "courier-1", 30);

        service.onEventRecorded(delivered);

        verify(locationRepository).deleteById("courier-1");
    }

    @Test
    @DisplayName("Location is kept on delivery while the courier still carries other parcels")
    void keepsLocationWhileCourierBusy() {
        ParcelTrackingState existing = new ParcelTrackingState("TRK-1", "parcel-1");
        existing.setCourierId("courier-1");
        when(stateRepository.findById("TRK-1")).thenReturn(Optional.of(existing));
        when(stateRepository.existsByCourierIdAndStatusIn(eq("courier-1"), any())).thenReturn(true);
        TrackingEvent delivered = record("delivered", "courier-1", 30);

        service.onEventRecorded(delivered);

        verify(locationRepository, never()).deleteById(any());
    }
}
