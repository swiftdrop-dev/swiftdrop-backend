package com.swiftdrop.tracking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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


@Service
public class CourierLocationService {

    static final Duration MIN_INTERVAL = Duration.ofSeconds(2);
    static final Duration MAX_FIX_AGE = Duration.ofMinutes(2);
    static final Duration MAX_CLOCK_SKEW = Duration.ofSeconds(30);
    /** Positions older than this are not shown to customers at all. */
    static final Duration SHAREABLE_AGE = Duration.ofMinutes(10);

    private final CourierLocationRepository locationRepository;
    private final ParcelTrackingStateRepository stateRepository;
    private final RealtimePublisher realtimePublisher;
    private final Clock clock;
    private final Map<String, Instant> lastAcceptedAt = new ConcurrentHashMap<>();

    public CourierLocationService(CourierLocationRepository locationRepository,
                                  ParcelTrackingStateRepository stateRepository,
                                  RealtimePublisher realtimePublisher,
                                  Clock clock) {
        this.locationRepository = locationRepository;
        this.stateRepository = stateRepository;
        this.realtimePublisher = realtimePublisher;
        this.clock = clock;
    }

    @Transactional
    public CourierLocationUpdateResponse recordLocation(String courierId, CourierLocationUpdateRequest request) {
        Instant now = clock.instant();
        validate(request, now);
        enforceRateLimit(courierId, now);

        List<ParcelTrackingState> activeParcels = stateRepository.findByCourierIdAndStatusIn(
                courierId, ParcelTrackingState.LOCATION_SHARING_STATUSES);
        if (activeParcels.isEmpty()) {
            // Not on an active delivery: nothing is stored here and no customer sees it. The fix goes to dispatch
            // only, which keeps it for matching while the courier is on duty (D13) and drops it otherwise.
            realtimePublisher.publishDispatchLocationAfterCommit(courierId, request.latitude(), request.longitude(),
                    request.recordedAt());
            return new CourierLocationUpdateResponse(false, 0);
        }

        CourierLocation location = locationRepository.findById(courierId).orElseGet(() -> new CourierLocation(courierId));
        if (location.getRecordedAt() != null && !request.recordedAt().isAfter(location.getRecordedAt())) {
            // Out-of-order delivery from the device (e.g. a retried request); keep the newer fix.
            return new CourierLocationUpdateResponse(false, 0);
        }

        location.update(
                toCoordinate(request.latitude()),
                toCoordinate(request.longitude()),
                request.accuracyMeters(),
                request.headingDegrees(),
                request.speedMps(),
                request.recordedAt(),
                now);
        locationRepository.save(location);

        List<String> trackingNumbers = activeParcels.stream().map(ParcelTrackingState::getTrackingNumber).toList();
        CourierLocationView view = toView(location);
        realtimePublisher.publishLocationAfterCommit(new CourierLocationMessage(trackingNumbers, view));
        realtimePublisher.publishDispatchLocationAfterCommit(courierId, view);
        return new CourierLocationUpdateResponse(true, trackingNumbers.size());
    }

    
    @Transactional(readOnly = true)
    public Optional<CourierLocationView> findShareableLocation(ParcelTrackingState state) {
        if (state == null || !state.isSharingLocation()) {
            return Optional.empty();
        }
        Instant oldestShareable = clock.instant().minus(SHAREABLE_AGE);
        return locationRepository.findById(state.getCourierId())
                .filter(location -> location.getRecordedAt().isAfter(oldestShareable))
                .map(CourierLocationService::toView);
    }

    private void validate(CourierLocationUpdateRequest request, Instant now) {
        if (!Double.isFinite(request.latitude()) || !Double.isFinite(request.longitude())) {
            throw new InvalidLocationException("Coordinates must be finite numbers");
        }
        if (request.recordedAt().isAfter(now.plus(MAX_CLOCK_SKEW))) {
            throw new InvalidLocationException("recordedAt is in the future; check the device clock");
        }
        if (request.recordedAt().isBefore(now.minus(MAX_FIX_AGE))) {
            throw new InvalidLocationException("recordedAt is older than " + MAX_FIX_AGE.toMinutes() + " minutes");
        }
    }

    private void enforceRateLimit(String courierId, Instant now) {
        Instant[] rejectedUntil = new Instant[1];
        lastAcceptedAt.compute(courierId, (key, last) -> {
            if (last != null && now.isBefore(last.plus(MIN_INTERVAL))) {
                rejectedUntil[0] = last.plus(MIN_INTERVAL);
                return last;
            }
            return now;
        });
        if (rejectedUntil[0] != null) {
            long seconds = Math.max(1, Duration.between(now, rejectedUntil[0]).toSeconds() + 1);
            throw new LocationRateLimitedException(seconds);
        }
    }

    private static BigDecimal toCoordinate(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
    }

    static CourierLocationView toView(CourierLocation location) {
        return new CourierLocationView(
                location.getLatitude().doubleValue(),
                location.getLongitude().doubleValue(),
                location.getAccuracyMeters(),
                location.getHeadingDegrees(),
                location.getSpeedMps(),
                location.getRecordedAt());
    }
}
