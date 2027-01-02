package com.swiftdrop.tracking.service;

import java.util.Locale;
import java.util.Arrays;
import com.swiftdrop.tracking.client.ParcelServiceClient;
import com.swiftdrop.tracking.client.dto.ParcelResponseDto;
import com.swiftdrop.tracking.dto.response.CustomerTrackingResponse;
import com.swiftdrop.tracking.dto.response.PublicTrackingResponse;
import com.swiftdrop.tracking.dto.response.TrackingTimelineItemDto;
import com.swiftdrop.tracking.entity.TrackingEvent;
import com.swiftdrop.tracking.exception.AccessDeniedException;
import com.swiftdrop.tracking.exception.ResourceNotFoundException;
import com.swiftdrop.tracking.exception.UnauthorizedException;
import com.swiftdrop.tracking.repository.TrackingEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class TrackingQueryService {

    private static final Logger log = LoggerFactory.getLogger(TrackingQueryService.class);
    private static final Set<String> PRIVILEGED_ROLES = Set.of("ADMIN", "DISPATCHER", "STAFF");

    private final TrackingEventRepository trackingEventRepository;
    private final ParcelServiceClient parcelServiceClient;

    public TrackingQueryService(TrackingEventRepository trackingEventRepository) {
        this(trackingEventRepository, null);
    }

    @Autowired
    public TrackingQueryService(TrackingEventRepository trackingEventRepository,
                                ParcelServiceClient parcelServiceClient) {
        this.trackingEventRepository = trackingEventRepository;
        this.parcelServiceClient = parcelServiceClient;
    }

    @Transactional(readOnly = true)
    public PublicTrackingResponse getPublicTracking(String trackingNumber) {
        List<TrackingEvent> events = trackingEventRepository.findByTrackingNumberOrderByTimestampAscCreatedAtAsc(trackingNumber);
        if (events == null || events.isEmpty()) {
            throw new ResourceNotFoundException("No tracking records found for tracking number: " + trackingNumber);
        }

        TrackingEvent first = events.get(0);
        EffectiveState effective = computeEffectiveState(events);

        List<TrackingTimelineItemDto> timeline = PublicLocationRedactor.redact(buildTimeline(events));

        return new PublicTrackingResponse(
                first.getTrackingNumber(),
                effective.status(),
                effective.timestamp(),
                timeline
        );
    }

    @Transactional(readOnly = true)
    public CustomerTrackingResponse getCustomerTracking(String trackingNumber, String userId, String userRoles) {
        if (userId == null || userId.isBlank()) {
            throw new UnauthorizedException("Authentication required to access detailed tracking");
        }

        List<TrackingEvent> events = trackingEventRepository.findByTrackingNumberOrderByTimestampAscCreatedAtAsc(trackingNumber);
        if (events == null || events.isEmpty()) {
            throw new ResourceNotFoundException("No tracking records found for tracking number: " + trackingNumber);
        }

        verifyOwnership(trackingNumber, userId, userRoles, events);

        TrackingEvent first = events.get(0);
        EffectiveState effective = computeEffectiveState(events);

        List<TrackingTimelineItemDto> timeline = buildTimeline(events);

        return new CustomerTrackingResponse(
                first.getTrackingNumber(),
                first.getParcelId(),
                effective.status(),
                effective.timestamp(),
                timeline
        );
    }

    /** Whole role names only, from a comma-separated list, with or without the ROLE_ prefix. */
    private static boolean isPrivileged(String userRoles) {
        return userRoles != null && Arrays.stream(userRoles.toUpperCase(Locale.ROOT).split(","))
                .map(role -> role.trim().replaceFirst("^ROLE_", ""))
                .anyMatch(PRIVILEGED_ROLES::contains);
    }

    public void verifyOwnership(String trackingNumber, String userId, String userRoles, List<TrackingEvent> events) {
        if (isPrivileged(userRoles)) {
            return;
        }

        String ownerId = null;
        for (TrackingEvent event : events) {
            if (event.getCustomerId() != null && !event.getCustomerId().isBlank()) {
                ownerId = event.getCustomerId();
                break;
            }
        }

        if (ownerId == null && parcelServiceClient != null) {
            ParcelResponseDto parcel = parcelServiceClient.getParcelByTrackingNumber(trackingNumber);
            if (parcel != null && parcel.getSenderId() != null) {
                ownerId = parcel.getSenderId();
            }
        }

        if (ownerId == null || !ownerId.trim().equalsIgnoreCase(userId.trim())) {
            log.warn("Access denied: user [{}] is not authorized to view tracking for parcel owned by [{}]", userId, ownerId);
            throw new AccessDeniedException("Access denied: You do not have permission to view detailed tracking for this parcel");
        }
    }

    public record EffectiveState(String status, Instant timestamp) {}

    private static final Set<String> TERMINAL_STATUSES = Set.of("delivered", "cancelled", "returned");

    private static final Map<String, Set<String>> ALLOWED_FORWARD_TRANSITIONS = Map.of(
            "pending", Set.of("assigned", "picked_up", "in_transit", "out_for_delivery", "delivery_failed", "failed", "cancelled"),
            "assigned", Set.of("picked_up", "in_transit", "out_for_delivery", "delivery_failed", "failed", "cancelled"),
            "picked_up", Set.of("in_transit", "out_for_delivery", "delivery_failed", "failed", "cancelled"),
            "in_transit", Set.of("out_for_delivery", "delivery_failed", "failed", "returned", "cancelled"),
            "out_for_delivery", Set.of("delivery_failed", "failed", "in_transit", "returned", "cancelled"),
            "delivery_failed", Set.of("out_for_delivery", "in_transit", "returned", "cancelled"),
            "failed", Set.of("out_for_delivery", "in_transit", "returned", "cancelled")
    );

    public EffectiveState computeEffectiveState(List<TrackingEvent> events) {
        if (events == null || events.isEmpty()) {
            return new EffectiveState("pending", Instant.now());
        }

        // Sort events chronologically by business event timestamp, tie-breaking by arrival createdAt
        List<TrackingEvent> sorted = events.stream()
                .sorted(Comparator.comparing(TrackingEvent::getTimestamp, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(TrackingEvent::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        String effectiveStatus = "pending";
        Instant effectiveTimestamp = sorted.get(0).getTimestamp();

        for (TrackingEvent event : sorted) {
            String nextStatus = normalizeStatus(event.getStatus());

            // 1. Terminal states (DELIVERED, CANCELLED, RETURNED) are distinct and once reached cannot be replaced or regressed
            if (isTerminalStatus(effectiveStatus)) {
                continue;
            }

            // 2. Any active delivery state can transition to a terminal state
            if (isTerminalStatus(nextStatus)) {
                effectiveStatus = nextStatus;
                effectiveTimestamp = event.getTimestamp();
                continue;
            }

            // 3. Duplicate event with same status does not regress state
            if (nextStatus.equals(effectiveStatus)) {
                if (event.getTimestamp() != null && (effectiveTimestamp == null || event.getTimestamp().isAfter(effectiveTimestamp))) {
                    effectiveTimestamp = event.getTimestamp();
                }
                continue;
            }

            // 4. Non-linear lifecycle transitions (including delivery_failed -> retry via out_for_delivery / in_transit)
            if (isValidLifecycleTransition(effectiveStatus, nextStatus)) {
                effectiveStatus = nextStatus;
                effectiveTimestamp = event.getTimestamp();
            }
            // 5. Delayed out-of-order events from prior lifecycle phases are ignored for effective status
        }

        return new EffectiveState(effectiveStatus, effectiveTimestamp);
    }

    List<TrackingTimelineItemDto> buildTimeline(List<TrackingEvent> events) {
        if (events == null || events.isEmpty()) {
            return List.of();
        }
        List<TrackingTimelineItemDto> items = new ArrayList<>();
        TrackingTimelineItemDto last = null;

        for (TrackingEvent e : events) {
            TrackingTimelineItemDto item = new TrackingTimelineItemDto(
                    e.getStatus(),
                    e.getTitle(),
                    e.getDescription(),
                    e.getTimestamp(),
                    e.getLocation()
            );

            if (last != null && isDuplicateMilestone(last, item)) {
                continue;
            }

            items.add(item);
            last = item;
        }
        return items;
    }

    private boolean isDuplicateMilestone(TrackingTimelineItemDto prev, TrackingTimelineItemDto curr) {
        if (prev == null || curr == null) return false;
        boolean sameStatus = Objects.equals(prev.status(), curr.status());
        if (!sameStatus) {
            return false;
        }
        if (Objects.equals(prev.timestamp(), curr.timestamp())) {
            return true;
        }
        return Objects.equals(prev.title(), curr.title())
                && Objects.equals(prev.description(), curr.description())
                && Objects.equals(prev.location(), curr.location());
    }

    private boolean isValidLifecycleTransition(String current, String next) {
        if (current == null || next == null) return false;
        Set<String> allowed = ALLOWED_FORWARD_TRANSITIONS.get(current.toLowerCase(Locale.ROOT));
        return allowed != null && allowed.contains(next.toLowerCase(Locale.ROOT));
    }

    private boolean isTerminalStatus(String status) {
        if (status == null) return false;
        return TERMINAL_STATUSES.contains(status.toLowerCase(Locale.ROOT));
    }

    public static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return "pending";
        }
        String s = status.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "created", "pending_dispatch" -> "pending";
            case "assigned_pending_acceptance", "accepted" -> "assigned";
            case "failed" -> "delivery_failed";
            default -> s;
        };
    }
}
