package com.swiftdrop.tracking.service;

import java.time.Clock;
import java.util.List;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.swiftdrop.tracking.dto.response.TrackingTimelineItemDto;
import com.swiftdrop.tracking.entity.ParcelTrackingState;
import com.swiftdrop.tracking.entity.TrackingEvent;
import com.swiftdrop.tracking.realtime.RealtimePublisher;
import com.swiftdrop.tracking.realtime.TrackingStatusMessage;
import com.swiftdrop.tracking.repository.CourierLocationRepository;
import com.swiftdrop.tracking.repository.ParcelTrackingStateRepository;
import com.swiftdrop.tracking.repository.TrackingEventRepository;

/**
 * Maintains the {@link ParcelTrackingState} projection as lifecycle events are recorded and announces
 * status changes to live streams once the transaction commits.
 */
@Service
public class TrackingStateService {

    private static final Logger log = LoggerFactory.getLogger(TrackingStateService.class);

    private final TrackingEventRepository eventRepository;
    private final ParcelTrackingStateRepository stateRepository;
    private final CourierLocationRepository locationRepository;
    private final TrackingQueryService trackingQueryService;
    private final RealtimePublisher realtimePublisher;
    private final Clock clock;

    public TrackingStateService(TrackingEventRepository eventRepository,
                                ParcelTrackingStateRepository stateRepository,
                                CourierLocationRepository locationRepository,
                                TrackingQueryService trackingQueryService,
                                RealtimePublisher realtimePublisher,
                                Clock clock) {
        this.eventRepository = eventRepository;
        this.stateRepository = stateRepository;
        this.locationRepository = locationRepository;
        this.trackingQueryService = trackingQueryService;
        this.realtimePublisher = realtimePublisher;
        this.clock = clock;
    }

    /** Must run inside the transaction that persisted {@code recorded}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ParcelTrackingState onEventRecorded(TrackingEvent recorded) {
        String trackingNumber = recorded.getTrackingNumber();
        List<TrackingEvent> events = eventRepository.findByTrackingNumberOrderByTimestampAscCreatedAtAsc(trackingNumber);
        TrackingQueryService.EffectiveState effective = trackingQueryService.computeEffectiveState(events);

        ParcelTrackingState state = stateRepository.findById(trackingNumber)
                .orElseGet(() -> new ParcelTrackingState(trackingNumber, recorded.getParcelId()));
        String previousStatus = state.getStatus();

        state.setParcelId(recorded.getParcelId());
        // The newest identifiers in the log win; events without them (e.g. some status updates) keep what is known
        String customerId = latestNonBlank(events, TrackingEvent::getCustomerId);
        if (customerId != null) {
            state.setCustomerId(customerId);
        }
        String courierId = latestNonBlank(events, TrackingEvent::getCourierId);
        if (courierId != null) {
            state.setCourierId(courierId);
        }
        state.setStatus(effective.status());
        state.setStatusUpdatedAt(effective.timestamp() != null ? effective.timestamp() : clock.instant());
        state.setUpdatedAt(clock.instant());
        stateRepository.save(state);

        if (state.isTerminal() && state.getCourierId() != null) {
            purgeLocationIfCourierIdle(state.getCourierId());
        }

        TrackingTimelineItemDto item = new TrackingTimelineItemDto(
                recorded.getStatus(),
                recorded.getTitle(),
                recorded.getDescription(),
                recorded.getTimestamp(),
                recorded.getLocation());
        realtimePublisher.publishStatusAfterCommit(
                new TrackingStatusMessage(trackingNumber, state.getStatus(), state.getStatusUpdatedAt(), item));

        log.debug("Tracking state updated [tracking={}, {} -> {}]", trackingNumber, previousStatus, state.getStatus());
        return state;
    }

    /** Data minimisation: a courier's position is only retained while they carry an active parcel. */
    private void purgeLocationIfCourierIdle(String courierId) {
        stateRepository.flush();
        boolean stillCarrying = stateRepository.existsByCourierIdAndStatusIn(
                courierId, ParcelTrackingState.LOCATION_SHARING_STATUSES);
        if (!stillCarrying && locationRepository.existsById(courierId)) {
            locationRepository.deleteById(courierId);
            log.info("Removed last-known location for courier [{}]: no active deliveries", courierId);
        }
    }

   
    private static String latestNonBlank(List<TrackingEvent> events, Function<TrackingEvent, String> field) {
        for (int i = events.size() - 1; i >= 0; i--) {
            String value = field.apply(events.get(i));
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
