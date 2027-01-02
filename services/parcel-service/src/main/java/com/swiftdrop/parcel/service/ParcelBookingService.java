package com.swiftdrop.parcel.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.client.PricingServiceClient;
import com.swiftdrop.parcel.dto.request.CreateParcelBookingRequest;
import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.exception.InvalidRequestException;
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
import java.util.Locale;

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
        return bookParcel(request, senderId, null);
    }

    /**
     * @param senderEmail the booking customer's account email from their token, or null when the booker is a
     *                    service (merchant orders); the delivery OTP falls back to it when there is no recipient email.
     */
    @Transactional
    public Parcel bookParcel(CreateParcelBookingRequest request, String senderId, String senderEmail) {
        String parcelId = "prc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String trackingNumber = String.format("SWF-%d-%08X",
                LocalDate.now().getYear(),
                UUID.randomUUID().hashCode() & 0xFFFFFFFFL);

        Parcel parcel = new Parcel(parcelId, null);
        parcel.setEstimatedDeliveryDate(null);
        parcel.setRecipientName(request.recipientName());
        parcel.setRecipientPhone(request.recipientPhone());
        parcel.setRecipientAddress(request.recipientAddress());
        parcel.setRecipientEmail(normalizeEmail(request.recipientEmail()));
        parcel.setSenderEmail(normalizeEmail(senderEmail));
        parcel.changeStatus("CREATED");

        parcel.setSenderId(senderId);
        parcel.setSenderName(blankToNull(request.senderName()));
        parcel.setSenderPhone(blankToNull(request.senderPhone()));
        parcel.setPickupAddress(request.pickupAddress());
        // D13: the pins exactly as given (validated as pairs inside Sri Lanka); never geocoded or defaulted.
        parcel.setPickupLocation(request.pickupLatitude(), request.pickupLongitude());
        parcel.setDeliveryLocation(request.deliveryLatitude(), request.deliveryLongitude());
        parcel.setWeightKg(request.weightKg());
        parcel.setParcelSize(request.parcelSize() != null ? request.parcelSize() : "STANDARD");
        parcel.setDescription(request.description());
        parcel.setFragile(Boolean.TRUE.equals(request.fragile()));
        parcel.setTotalFee(authoritativeFee(request));
        parcel.setPaymentMethod(request.paymentMethod() != null ? request.paymentMethod() : "COD");
        parcel.setCodAmount(request.codAmount());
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
        event.setPickupLatitude(saved.getPickupLatitude());
        event.setPickupLongitude(saved.getPickupLongitude());
        event.setDeliveryLatitude(saved.getDeliveryLatitude());
        event.setDeliveryLongitude(saved.getDeliveryLongitude());
        event.setWeightKg(saved.getWeightKg());
        event.setParcelSize(saved.getParcelSize());
        event.setFragile(saved.getFragile());
        // D35: dispatch files the job under the pickup zone (zones are owned by pricing-service).
        event.setZoneCode(blankToNull(request.fromZoneCode()));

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

    private static String normalizeEmail(String value) {
        String email = blankToNull(value);
        return email == null ? null : email.toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
