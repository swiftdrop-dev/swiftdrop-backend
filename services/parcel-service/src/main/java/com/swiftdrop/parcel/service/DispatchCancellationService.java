package com.swiftdrop.parcel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.entity.ParcelStatusHistory;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.exception.ParcelNotFoundException;
import com.swiftdrop.parcel.repository.ParcelAssignmentRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryOtpChallengeRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryPhotoProofRepository;
import com.swiftdrop.parcel.repository.ParcelRepository;
import com.swiftdrop.parcel.repository.ParcelStatusHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Applies a dispatcher's cancellation (dispatch-service DISPATCH_CANCELLED) to the parcel (D41).
 * Idempotent: a parcel that is already delivered, cancelled or returned is left alone.
 */
@Service
public class DispatchCancellationService {

    private static final Logger log = LoggerFactory.getLogger(DispatchCancellationService.class);
    static final String ACTOR = "DISPATCH_SERVICE";
    private static final Set<String> TERMINAL = Set.of(
            ParcelStatusTransitionValidator.DELIVERED,
            ParcelStatusTransitionValidator.CANCELLED,
            ParcelStatusTransitionValidator.RETURNED);

    private final ParcelRepository parcelRepository;
    private final ParcelAssignmentRepository assignmentRepository;
    private final ParcelDeliveryOtpChallengeRepository otpChallengeRepository;
    private final ParcelDeliveryPhotoProofRepository photoProofRepository;
    private final ParcelStatusHistoryRepository historyRepository;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final Clock clock;

    public DispatchCancellationService(ParcelRepository parcelRepository,
                                       ParcelAssignmentRepository assignmentRepository,
                                       ParcelDeliveryOtpChallengeRepository otpChallengeRepository,
                                       ParcelDeliveryPhotoProofRepository photoProofRepository,
                                       ParcelStatusHistoryRepository historyRepository,
                                       OutboxEventService outboxEventService,
                                       ObjectMapper objectMapper,
                                       ApplicationEventPublisher applicationEventPublisher,
                                       Clock clock) {
        this.parcelRepository = parcelRepository;
        this.assignmentRepository = assignmentRepository;
        this.otpChallengeRepository = otpChallengeRepository;
        this.photoProofRepository = photoProofRepository;
        this.historyRepository = historyRepository;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.applicationEventPublisher = applicationEventPublisher;
        this.clock = clock;
    }

    /**
     * Cancels the parcel and ends its active assignment (outstanding delivery OTPs and unused photo proofs too).
     * The PARCEL_CANCELLED event reuses the dispatch event's id: tracking-service, which already recorded the
     * cancellation from dispatch, skips it as a duplicate, while notification and merchant webhooks get it once.
     *
     * @return true if the parcel changed, false if it was already terminal
     */
    @Transactional
    public boolean cancel(String parcelId, String dispatchEventId, String reason) {
        var parcel = parcelRepository.findByIdForUpdate(parcelId)
                .orElseThrow(() -> new ParcelNotFoundException(parcelId));
        String originalStatus = parcel.getStatus();
        String previous = originalStatus == null ? "" : originalStatus.toLowerCase(Locale.ROOT);
        if (TERMINAL.contains(previous)) {
            log.info("Dispatch cancellation ignored for {} parcel parcelId={}", previous, parcelId);
            return false;
        }
        Instant now = clock.instant();

        // Lock order as in ParcelAssignmentService: parcel row, then assignment row.
        assignmentRepository.findActiveByParcelIdForUpdate(parcelId).ifPresent(active -> {
            photoProofRepository.invalidateUnconsumedByAssignmentId(active.getId(), now);
            active.closeAt(now);
            assignmentRepository.saveAndFlush(active);
        });
        var challenges = otpChallengeRepository.findUsableByParcelIdForUpdate(parcelId);
        challenges.forEach(challenge -> challenge.invalidateAt(now));
        if (!challenges.isEmpty()) {
            otpChallengeRepository.saveAllAndFlush(challenges);
        }

        parcel.changeStatus(ParcelStatusTransitionValidator.CANCELLED);
        parcelRepository.saveAndFlush(parcel);
        historyRepository.saveAndFlush(new ParcelStatusHistory(parcelId, originalStatus,
                ParcelStatusTransitionValidator.CANCELLED, now, ACTOR, null));

        Map<String, Object> event = new HashMap<>();
        event.put("eventId", dispatchEventId != null && !dispatchEventId.isBlank()
                ? dispatchEventId : UUID.randomUUID().toString());
        event.put("eventType", "PARCEL_CANCELLED");
        event.put("eventVersion", "1.0");
        event.put("occurredAt", now.toString());
        event.put("parcelId", parcel.getId());
        event.put("trackingNumber", parcel.getTrackingNumber());
        event.put("status", ParcelStatusTransitionValidator.CANCELLED);
        event.put("senderId", parcel.getSenderId());
        event.put("customerId", parcel.getSenderId());
        event.put("description", reason == null || reason.isBlank() ? "Cancelled by dispatch" : reason);
        try {
            // Inside the transaction: a failure rolls the cancellation back and the message goes to the DLQ.
            outboxEventService.saveEvent("PARCEL", parcel.getId(), "PARCEL_CANCELLED", objectMapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize PARCEL_CANCELLED for parcel " + parcelId, e);
        }
        applicationEventPublisher.publishEvent(new ParcelBookedApplicationEvent(parcel.getId()));
        log.info("Parcel cancelled by dispatch: parcelId={}, previousStatus={}", parcelId, previous);
        return true;
    }
}
