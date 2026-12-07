package com.swiftdrop.parcel.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.client.PricingServiceClient;
import com.swiftdrop.parcel.dto.request.CreateParcelBookingRequest;
import com.swiftdrop.parcel.dto.response.ParcelFeedbackResponse;
import com.swiftdrop.parcel.entity.OutboxEvent;
import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.exception.ParcelNotFoundException;
import com.swiftdrop.parcel.exception.ParcelStatusConflictException;
import com.swiftdrop.parcel.repository.ParcelRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ParcelBookingServiceTest {

    @Mock
    private ParcelRepository parcelRepository;

    @Mock
    private OutboxEventService outboxEventService;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    @Mock
    private PricingServiceClient pricingServiceClient;

    private ObjectMapper objectMapper;
    private ParcelBookingService parcelBookingService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        parcelBookingService = new ParcelBookingService(
                parcelRepository,
                outboxEventService,
                objectMapper,
                applicationEventPublisher,
                pricingServiceClient
        );
        lenient().when(pricingServiceClient.calculateEstimate(any(), any(), any(), any()))
                .thenReturn(new BigDecimal("850.00"));
    }

    @Test
    void bookingSucceeds_createsParcelAndOutboxEventInSameTransaction() {
        CreateParcelBookingRequest request = new CreateParcelBookingRequest(
                "Nimal Silva",
                "+94771234567",
                "100 Galle Road, Colombo 03",
                "12 Warehouse Road, Colombo 10",
                "Fragile tea boxes",
                new BigDecimal("4.50"),
                "EXPRESS",
                true,
                "COD",
                new BigDecimal("1.00"),
                "Kamal Sender",
                "+94770000000",
                "ZONE_WP_COLOMBO",
                "ZONE_CP_KANDY",
                "STANDARD"
        );

        when(parcelRepository.save(any(Parcel.class))).thenAnswer(inv -> inv.getArgument(0));

        Parcel saved = parcelBookingService.bookParcel(request, "cust-101");

        assertNotNull(saved);
        assertEquals("cust-101", saved.getSenderId());
        assertEquals("CREATED", saved.getStatus());
        assertEquals(new BigDecimal("4.50"), saved.getWeightKg());
        assertEquals(new BigDecimal("850.00"), saved.getTotalFee());
        assertEquals("Kamal Sender", saved.getSenderName());
        assertEquals("+94770000000", saved.getSenderPhone());
        assertNotEquals(saved.getRecipientName(), saved.getSenderName());
        assertTrue(saved.getFragile());

        // Verify outbox event was saved with aggregate type and id
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(outboxEventService).saveEvent(
                eq("PARCEL"),
                eq(saved.getId()),
                eq("PARCEL_CREATED"),
                payloadCaptor.capture()
        );

        String payload = payloadCaptor.getValue();
        assertTrue(payload.contains(saved.getId()));
        assertTrue(payload.contains(saved.getTrackingNumber()));
        assertTrue(payload.contains("100 Galle Road, Colombo 03"));
        assertTrue(payload.contains("HIGH")); // Fragile or EXPRESS implies HIGH priority

        // Verify application event published for after-commit listener
        verify(applicationEventPublisher).publishEvent(any(ParcelBookedApplicationEvent.class));
    }

    @Test
    void bookingFailsOnSave_doesNotLeavePublishableEvent() {
        CreateParcelBookingRequest request = new CreateParcelBookingRequest(
                "Nimal Silva",
                "+94771234567",
                "100 Galle Road, Colombo 03",
                "12 Warehouse Road, Colombo 10",
                "Test",
                new BigDecimal("2.00"),
                "STANDARD",
                false,
                "COD",
                new BigDecimal("500.00"),
                "Kamal Sender",
                "+94770000000",
                "ZONE_WP_COLOMBO",
                "ZONE_WP_COLOMBO",
                "STANDARD"
        );

        when(parcelRepository.save(any(Parcel.class))).thenThrow(new RuntimeException("Database error"));

        assertThrows(RuntimeException.class, () -> parcelBookingService.bookParcel(request, "cust-101"));

        // Outbox event must NOT be saved when parcel saving fails
        verifyNoInteractions(outboxEventService);
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void bookingPreservesOptionalDeclaredValueAndSpecialInstructions() {
        CreateParcelBookingRequest request = new CreateParcelBookingRequest(
                "Nimal Silva",
                "+94771234567",
                "100 Galle Road, Colombo 03",
                "12 Warehouse Road, Colombo 10",
                "Electronics",
                new BigDecimal("2.00"),
                "STANDARD",
                true,
                "PREPAID",
                null,
                "Kamal Sender",
                "+94779998888",
                "ZONE_WP_COLOMBO",
                "ZONE_CP_KANDY",
                "STANDARD",
                new BigDecimal("25000"),
                "Leave with reception"
        );

        when(parcelRepository.save(any(Parcel.class))).thenAnswer(inv -> inv.getArgument(0));

        Parcel saved = parcelBookingService.bookParcel(request, "cust-101");

        assertEquals("+94779998888", saved.getSenderPhone());
        assertNotNull(saved.getDescription());
        assertTrue(saved.getDescription().contains("Electronics"));
        assertTrue(saved.getDescription().contains("Declared Value: LKR 25000"));
        assertTrue(saved.getDescription().contains("Instructions: Leave with reception"));
    }

    @Test
    void submitFeedback_succeedsForDeliveredParcelOwnedByCustomer() {
        Parcel delivered = new Parcel("prc-deliv-1", null, "SWF-2026-DELIV1", "delivered",
                null, "Nimal Silva", "+94771234567", "Colombo");
        delivered.setSenderId("cust-101");

        when(parcelRepository.findById("prc-deliv-1")).thenReturn(Optional.of(delivered));

        ParcelFeedbackResponse response = parcelBookingService.submitFeedback(
                "prc-deliv-1", "cust-101", 5, "Fast delivery!");

        assertEquals("prc-deliv-1", response.parcelId());
        assertEquals("SWF-2026-DELIV1", response.trackingNumber());
        assertEquals(5, response.rating());
        assertEquals("Fast delivery!", response.comment());
        assertNotNull(response.submittedAt());

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(outboxEventService).saveEvent(
                eq("PARCEL"),
                eq("prc-deliv-1"),
                eq("CUSTOMER_FEEDBACK_SUBMITTED"),
                payloadCaptor.capture()
        );
        assertTrue(payloadCaptor.getValue().contains("\"rating\":5"));
        assertTrue(payloadCaptor.getValue().contains("Fast delivery!"));
    }

    @Test
    void submitFeedback_rejectsNonOwnerAndNonDeliveredParcel() {
        Parcel delivered = new Parcel("prc-deliv-2", null, "SWF-2026-DELIV2", "delivered",
                null, "Nimal Silva", "+94771234567", "Colombo");
        delivered.setSenderId("cust-owner");

        when(parcelRepository.findById("prc-deliv-2")).thenReturn(Optional.of(delivered));

        assertThrows(ParcelNotFoundException.class,
                () -> parcelBookingService.submitFeedback("prc-deliv-2", "cust-other", 4, "hi"));

        Parcel inTransit = new Parcel("prc-transit-1", null, "SWF-2026-TR1", "in_transit",
                null, "Nimal Silva", "+94771234567", "Colombo");
        inTransit.setSenderId("cust-owner");

        when(parcelRepository.findById("prc-transit-1")).thenReturn(Optional.of(inTransit));

        assertThrows(ParcelStatusConflictException.class,
                () -> parcelBookingService.submitFeedback("prc-transit-1", "cust-owner", 5, "too early"));
        verifyNoInteractions(outboxEventService);
    }

    @Test
    void getFeedback_returnsPersistedFeedbackForOwner_andRejectsOtherCustomer() {
        Parcel delivered = new Parcel("prc-fb-1", null, "SWF-2026-FB1", "delivered",
                null, "Nimal Silva", "+94771234567", "Colombo");
        delivered.setSenderId("cust-owner");

        String payload = "{\"eventId\":\"evt-1\",\"eventType\":\"CUSTOMER_FEEDBACK_SUBMITTED\","
                + "\"occurredAt\":\"2026-12-04T12:00:00Z\",\"parcelId\":\"prc-fb-1\","
                + "\"trackingNumber\":\"SWF-2026-FB1\",\"customerId\":\"cust-owner\","
                + "\"rating\":5,\"comment\":\"Great courier\"}";
        OutboxEvent fbEvent = new OutboxEvent("PARCEL", "prc-fb-1", "CUSTOMER_FEEDBACK_SUBMITTED", payload);

        when(parcelRepository.findById("prc-fb-1")).thenReturn(Optional.of(delivered));
        when(outboxEventService.findEventsForAggregate("prc-fb-1")).thenReturn(java.util.List.of(fbEvent));

        Optional<ParcelFeedbackResponse> found = parcelBookingService.getFeedback("prc-fb-1", "cust-owner", false);
        assertTrue(found.isPresent());
        assertEquals(5, found.get().rating());
        assertEquals("Great courier", found.get().comment());
        assertEquals("SWF-2026-FB1", found.get().trackingNumber());

        // Another customer must never receive this customer's feedback
        assertThrows(ParcelNotFoundException.class,
                () -> parcelBookingService.getFeedback("prc-fb-1", "cust-other", false));
    }
}
