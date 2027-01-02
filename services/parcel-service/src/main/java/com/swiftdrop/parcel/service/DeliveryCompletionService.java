package com.swiftdrop.parcel.service;

import com.swiftdrop.parcel.exception.InvalidRequestException;
import java.math.BigDecimal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.entity.ParcelStatusHistory;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.exception.CourierAssignmentMismatchException;
import com.swiftdrop.parcel.exception.ParcelNotFoundException;
import com.swiftdrop.parcel.exception.ParcelStatusConflictException;
import com.swiftdrop.parcel.repository.ParcelAssignmentRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryOtpChallengeRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryPhotoProofRepository;
import com.swiftdrop.parcel.repository.ParcelRepository;
import com.swiftdrop.parcel.repository.ParcelStatusHistoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Delivery completion core. trustedCourierId must come from the authenticated principal,
 * never from the request. The policy bean decides whether the proofs are acceptable.
 */
@Service
public class DeliveryCompletionService {

    private final ParcelRepository parcelRepository;
    private final ParcelAssignmentRepository assignmentRepository;
    private final ParcelDeliveryOtpChallengeRepository otpChallengeRepository;
    private final ParcelDeliveryPhotoProofRepository photoProofRepository;
    private final ParcelStatusHistoryRepository historyRepository;
    private final ParcelStatusTransitionValidator transitionValidator;
    private final DeliveryCompletionPolicy completionPolicy;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final Clock clock;

    public DeliveryCompletionService(ParcelRepository parcelRepository,
                                     ParcelAssignmentRepository assignmentRepository,
                                     ParcelDeliveryOtpChallengeRepository otpChallengeRepository,
                                     ParcelDeliveryPhotoProofRepository photoProofRepository,
                                     ParcelStatusHistoryRepository historyRepository,
                                     ParcelStatusTransitionValidator transitionValidator,
                                     DeliveryCompletionPolicy completionPolicy,
                                     Clock clock) {
        this(parcelRepository, assignmentRepository, otpChallengeRepository, photoProofRepository,
                historyRepository, transitionValidator, completionPolicy, null, null, null, clock);
    }

    @Autowired
    public DeliveryCompletionService(ParcelRepository parcelRepository,
                                     ParcelAssignmentRepository assignmentRepository,
                                     ParcelDeliveryOtpChallengeRepository otpChallengeRepository,
                                     ParcelDeliveryPhotoProofRepository photoProofRepository,
                                     ParcelStatusHistoryRepository historyRepository,
                                     ParcelStatusTransitionValidator transitionValidator,
                                     DeliveryCompletionPolicy completionPolicy,
                                     OutboxEventService outboxEventService,
                                     ObjectMapper objectMapper,
                                     ApplicationEventPublisher applicationEventPublisher,
                                     Clock clock) {
        this.parcelRepository = parcelRepository;
        this.assignmentRepository = assignmentRepository;
        this.otpChallengeRepository = otpChallengeRepository;
        this.photoProofRepository = photoProofRepository;
        this.historyRepository = historyRepository;
        this.transitionValidator = transitionValidator;
        this.completionPolicy = completionPolicy;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.applicationEventPublisher = applicationEventPublisher;
        this.clock = clock;
    }

    /**
     * Completes one in-transit parcel. The courier ID must already have been resolved
     * from a trusted internal identity; callers must not forward a body/header value as
     * this argument without authenticating its source.
     */
    @Transactional
    public DeliveryCompletionResult complete(String parcelId, UUID challengeId, UUID photoProofId,
                                             String trustedCourierId) {
        return complete(parcelId, challengeId, photoProofId, trustedCourierId, null);
    }

    /** @param codCollectedAmount the cash the courier says they took; must equal the parcel's COD amount, if it has one */
    @Transactional
    public DeliveryCompletionResult complete(String parcelId, UUID challengeId, UUID photoProofId,
                                             String trustedCourierId, BigDecimal codCollectedAmount) {
        if (parcelId == null || challengeId == null || photoProofId == null
                || trustedCourierId == null || trustedCourierId.isBlank()) {
            throw new IllegalArgumentException("Parcel, proof identifiers, and trusted courier identity are required");
        }

        // Global lock order: parcel -> active assignment -> OTP challenge -> photo proof.
        var parcel = parcelRepository.findByIdForUpdate(parcelId)
                .orElseThrow(() -> new ParcelNotFoundException(parcelId));
        var assignment = assignmentRepository.findActiveByParcelIdForUpdate(parcelId)
                .orElseThrow(() -> new ParcelStatusConflictException(
                        "Parcel has no current active courier assignment"));
        if (!trustedCourierId.equals(assignment.getCourierId())) {
            throw new CourierAssignmentMismatchException();
        }
        if (!Objects.equals(parcel.getCourierId(), assignment.getCourierId())) {
            throw new ParcelStatusConflictException("Parcel and active assignment courier do not match");
        }
        transitionValidator.validateDeliveryCompletion(parcel.getStatus());

        requireCashCollected(parcel.getCodAmount(), codCollectedAmount);

        var challenge = otpChallengeRepository.findByIdAndParcelIdForUpdate(challengeId, parcelId)
                .orElseThrow(() -> new ParcelStatusConflictException("Verified OTP proof was not found"));
        if (!challenge.getAssignmentId().equals(assignment.getId())
                || !challenge.getCourierId().equals(assignment.getCourierId())) {
            throw new ParcelStatusConflictException("OTP proof does not match the active assignment");
        }
        if (challenge.getVerifiedAt() == null || challenge.getOtpConsumedAt() == null
                || challenge.getProofConsumedAt() != null || challenge.getInvalidatedAt() != null) {
            throw new ParcelStatusConflictException("OTP proof is unverified, consumed, or invalidated");
        }

        var photoProof = photoProofRepository.findByIdAndAssignmentIdForUpdate(photoProofId, assignment.getId())
                .orElseThrow(() -> new ParcelStatusConflictException("Photo proof was not found for the active assignment"));
        if (!parcelId.equals(photoProof.getParcelId())
                || !assignment.getCourierId().equals(photoProof.getCourierId())) {
            throw new ParcelStatusConflictException("Photo proof does not match the active assignment");
        }
        if (photoProof.getVerifiedAt() == null || photoProof.getConsumedAt() != null
                || photoProof.getInvalidatedAt() != null) {
            throw new ParcelStatusConflictException("Photo proof is unverified, consumed, or invalidated");
        }

        Instant completedAt = clock.instant();
        // Enforces proof expiry and the delivered_at convention (UTC) before any mutation.
        var deliveredAt = completionPolicy.validateProofsAndMapDeliveredAt(
                challenge.getExpiresAt(), challenge.getVerifiedAt(), photoProof.getUploadedAt(),
                photoProof.getVerifiedAt(), completedAt);
        if (deliveredAt == null) {
            throw new IllegalStateException("Delivery completion policy returned no delivered_at value");
        }

        challenge.consumeProofAt(completedAt);
        photoProof.consumeAt(completedAt);
        String previousStatus = parcel.getStatus();
        parcel.completeDelivery(deliveredAt);
        parcelRepository.saveAndFlush(parcel);
        historyRepository.saveAndFlush(new ParcelStatusHistory(parcelId, previousStatus,
                ParcelStatusTransitionValidator.DELIVERED, completedAt, trustedCourierId, null));

        if (outboxEventService != null && objectMapper != null) {
            String eventType = "PARCEL_DELIVERED";
            Map<String, Object> event = new HashMap<>();
            event.put("eventId", UUID.randomUUID().toString());
            event.put("eventType", eventType);
            event.put("eventVersion", "1.0");
            event.put("occurredAt", completedAt.toString());
            event.put("parcelId", parcel.getId());
            event.put("trackingNumber", parcel.getTrackingNumber());
            event.put("status", "delivered");
            event.put("courierId", trustedCourierId);
            event.put("senderId", parcel.getSenderId());
            event.put("customerId", parcel.getSenderId());
            event.put("deliveredAt", deliveredAt.toString());
            if (parcel.getCodAmount() != null) {
                event.put("codAmount", parcel.getCodAmount().toPlainString());
            }
            try {
                String payload = objectMapper.writeValueAsString(event);
                outboxEventService.saveEvent("PARCEL", parcel.getId(), eventType, payload);
                if (applicationEventPublisher != null) {
                    applicationEventPublisher.publishEvent(new ParcelBookedApplicationEvent(parcel.getId()));
                }
            } catch (JsonProcessingException e) {
                // Roll back: a delivery nobody is told about would leave tracking, dispatch and reports out of date.
                throw new IllegalStateException("Could not serialize " + eventType + " for parcel " + parcelId, e);
            }
        }

        return new DeliveryCompletionResult(parcelId, ParcelStatusTransitionValidator.DELIVERED, completedAt);
    }

    private static void requireCashCollected(BigDecimal due, BigDecimal collected) {
        if (due != null && (collected == null || due.compareTo(collected) != 0)) {
            throw new InvalidRequestException("Collect LKR " + due.toPlainString()
                    + " from the recipient and confirm that amount to complete this delivery");
        }
        if (due == null && collected != null && collected.signum() != 0) {
            throw new InvalidRequestException("This parcel has no cash to collect");
        }
    }
}
