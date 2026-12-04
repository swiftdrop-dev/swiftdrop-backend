package com.swiftdrop.parcel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.client.PricingServiceClient;
import com.swiftdrop.parcel.dto.request.CreateParcelBookingRequest;
import com.swiftdrop.parcel.dto.response.ParcelFeedbackResponse;
import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.exception.InvalidRequestException;
import com.swiftdrop.parcel.exception.ParcelNotFoundException;
import com.swiftdrop.parcel.exception.ParcelStatusConflictException;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.event.ParcelCreatedEvent;
import com.swiftdrop.parcel.repository.ParcelRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Service
public class ParcelBookingService {

    private static final Logger log = LoggerFactory.getLogger(ParcelBookingService.class);

    private final ParcelRepository parcelRepository;
    private final OutboxEventService outboxEventService;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final PricingServiceClient pricingServiceClient;

    public ParcelBookingService(ParcelRepository parcelRepository,
                                OutboxEventService outboxEventService,
                                ObjectMapper objectMapper,
                                ApplicationEventPublisher applicationEventPublisher,
                                PricingServiceClient pricingServiceClient) {
        this.parcelRepository = parcelRepository;
        this.outboxEventService = outboxEventService;
        this.objectMapper = objectMapper;
        this.applicationEventPublisher = applicationEventPublisher;
        this.pricingServiceClient = pricingServiceClient;
    }

    @Transactional
    public Parcel bookParcel(CreateParcelBookingRequest request, String senderId) {
        String parcelId = "prc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String trackingNumber = String.format("SWF-%d-%08X",
                LocalDate.now().getYear(),
                UUID.randomUUID().hashCode() & 0xFFFFFFFFL);

        Parcel parcel = new Parcel(parcelId, null);
        parcel.setEstimatedDeliveryDate(null);
        parcel.setRecipientName(request.recipientName());
        parcel.setRecipientPhone(request.recipientPhone());
        parcel.setRecipientAddress(request.recipientAddress());
        parcel.changeStatus("CREATED");

        parcel.setSenderId(senderId);
        parcel.setSenderName(blankToNull(request.senderName()));
        parcel.setSenderPhone(blankToNull(request.senderPhone()));
        parcel.setPickupAddress(request.pickupAddress());
        parcel.setWeightKg(request.weightKg());
        parcel.setParcelSize(request.parcelSize() != null ? request.parcelSize() : "STANDARD");
        parcel.setDescription(buildDescription(request));
        parcel.setFragile(Boolean.TRUE.equals(request.fragile()));
        parcel.setTotalFee(authoritativeFee(request));
        parcel.setPaymentMethod(request.paymentMethod() != null ? request.paymentMethod() : "COD");
        parcel.setPaymentStatus("UNPAID");
        parcel.setTrackingNumber(trackingNumber);

        Parcel saved = parcelRepository.save(parcel);

        // Build domain event payload
        ParcelCreatedEvent event = new ParcelCreatedEvent();
        event.setEventId(UUID.randomUUID().toString());
        event.setEventType("PARCEL_CREATED");
        event.setEventVersion("1.0");
        event.setOccurredAt(Instant.now());
        event.setParcelId(saved.getId());
        event.setTrackingNumber(saved.getTrackingNumber());
        event.setSenderId(saved.getSenderId());
        event.setPickupAddress(saved.getPickupAddress());
        event.setDeliveryAddress(saved.getRecipientAddress());
        event.setWeightKg(saved.getWeightKg());
        event.setParcelSize(saved.getParcelSize());
        event.setFragile(saved.getFragile());

        String priority = "STANDARD";
        if (Boolean.TRUE.equals(saved.getFragile()) || "EXPRESS".equalsIgnoreCase(saved.getParcelSize())) {
            priority = "HIGH";
        }
        event.setPriority(priority);
        event.setTotalFee(saved.getTotalFee());

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ParcelCreatedEvent", e);
        }

        // Persist outbox event in same transaction
        outboxEventService.saveEvent("PARCEL", saved.getId(), "PARCEL_CREATED", payloadJson);

        // Publish application event for after-commit notification
        applicationEventPublisher.publishEvent(new ParcelBookedApplicationEvent(saved.getId()));

        log.info("Booked parcel [id={}, trackingNumber={}] and stored outbox event", saved.getId(), saved.getTrackingNumber());
        return saved;
    }

    @Transactional
    public ParcelFeedbackResponse submitFeedback(String parcelIdOrTracking, String authenticatedCustomerId,
                                                 int rating, String comment) {
        if (rating < 1 || rating > 5) {
            throw new InvalidRequestException("Rating must be between 1 and 5");
        }
        Parcel parcel = parcelRepository.findById(parcelIdOrTracking)
                .or(() -> parcelRepository.findByTrackingNumber(parcelIdOrTracking))
                .orElseThrow(() -> new ParcelNotFoundException(parcelIdOrTracking));

        if (parcel.getSenderId() == null || !parcel.getSenderId().equalsIgnoreCase(authenticatedCustomerId)) {
            throw new ParcelNotFoundException(parcelIdOrTracking);
        }
        if (!"delivered".equalsIgnoreCase(parcel.getStatus())) {
            throw new ParcelStatusConflictException("Feedback can only be submitted for delivered parcels");
        }

        String cleanComment = blankToNull(comment);
        Instant submittedAt = Instant.now();

        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("eventId", UUID.randomUUID().toString());
        payload.put("eventType", "CUSTOMER_FEEDBACK_SUBMITTED");
        payload.put("eventVersion", "1.0");
        payload.put("occurredAt", submittedAt.toString());
        payload.put("parcelId", parcel.getId());
        payload.put("trackingNumber", parcel.getTrackingNumber());
        payload.put("customerId", authenticatedCustomerId);
        payload.put("rating", rating);
        if (cleanComment != null) {
            payload.put("comment", cleanComment);
        }

        try {
            outboxEventService.saveEvent("PARCEL", parcel.getId(), "CUSTOMER_FEEDBACK_SUBMITTED",
                    objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize CUSTOMER_FEEDBACK_SUBMITTED", e);
        }

        log.info("Recorded customer feedback [rating={}] for parcel [{}]", rating, parcel.getId());
        return new ParcelFeedbackResponse(parcel.getId(), parcel.getTrackingNumber(), rating, cleanComment, submittedAt);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<ParcelFeedbackResponse> getFeedback(
            String parcelIdOrTracking, String authenticatedCustomerId, boolean allowPrivilegedRead) {
        Parcel parcel = parcelRepository.findById(parcelIdOrTracking)
                .or(() -> parcelRepository.findByTrackingNumber(parcelIdOrTracking))
                .orElseThrow(() -> new ParcelNotFoundException(parcelIdOrTracking));

        if (!allowPrivilegedRead
                && (parcel.getSenderId() == null || !parcel.getSenderId().equalsIgnoreCase(authenticatedCustomerId))) {
            throw new ParcelNotFoundException(parcelIdOrTracking);
        }

        return outboxEventService.findEventsForAggregate(parcel.getId()).stream()
                .filter(e -> "CUSTOMER_FEEDBACK_SUBMITTED".equals(e.getEventType()))
                .max(java.util.Comparator.comparing(
                        com.swiftdrop.parcel.entity.OutboxEvent::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .map(event -> parseFeedbackEvent(parcel, event));
    }

    private ParcelFeedbackResponse parseFeedbackEvent(Parcel parcel, com.swiftdrop.parcel.entity.OutboxEvent event) {
        try {
            com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(event.getPayload());
            int rating = node.path("rating").asInt(0);
            String comment = node.hasNonNull("comment") ? node.get("comment").asText() : null;
            Instant submittedAt = node.hasNonNull("occurredAt")
                    ? Instant.parse(node.get("occurredAt").asText())
                    : event.getCreatedAt();
            return new ParcelFeedbackResponse(parcel.getId(), parcel.getTrackingNumber(), rating, comment, submittedAt);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize CUSTOMER_FEEDBACK_SUBMITTED", e);
        }
    }

    private String buildDescription(CreateParcelBookingRequest request) {
        String base = blankToNull(request.description());
        String instructions = blankToNull(request.specialInstructions());
        BigDecimal declaredValue = request.declaredValue();

        StringBuilder sb = new StringBuilder();
        if (base != null) {
            sb.append(base);
        }
        if (declaredValue != null && declaredValue.compareTo(BigDecimal.ZERO) > 0) {
            if (!sb.isEmpty()) sb.append(" | ");
            sb.append("Declared Value: LKR ").append(declaredValue.stripTrailingZeros().toPlainString());
        }
        if (instructions != null) {
            if (!sb.isEmpty()) sb.append(" | ");
            sb.append("Instructions: ").append(instructions);
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private BigDecimal authoritativeFee(CreateParcelBookingRequest request) {
        String fromZone = blankToNull(request.fromZoneCode());
        String toZone = blankToNull(request.toZoneCode());
        if (fromZone == null || toZone == null) {
            throw new InvalidRequestException("Origin and destination zones are required");
        }
        return pricingServiceClient.calculateEstimate(
                request.weightKg(),
                fromZone,
                toZone,
                blankToNull(request.deliveryType()));
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
