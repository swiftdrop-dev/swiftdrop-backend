package com.swiftdrop.parcel.event.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.entity.ParcelAssignment;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.repository.ParcelRepository;
import com.swiftdrop.parcel.service.AssignmentOutcome;
import com.swiftdrop.parcel.service.DispatchCancellationService;
import com.swiftdrop.parcel.service.OutboxEventService;
import com.swiftdrop.parcel.service.ParcelAssignmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DispatchEventConsumerTest {

    @Mock
    private ParcelAssignmentService assignmentService;

    @Mock
    private ParcelRepository parcelRepository;

    @Mock
    private OutboxEventService outboxEventService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private DispatchCancellationService cancellationService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DispatchEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new DispatchEventConsumer(
                assignmentService,
                parcelRepository,
                outboxEventService,
                objectMapper,
                eventPublisher,
                cancellationService
        );
    }

    @Test
    void handleDispatchEvent_successfullyAssignsParcelAndUpdatesStatus() {
        String json = """
                {
                    "eventType": "COURIER_ACCEPTED",
                    "parcelId": "prc_001",
                    "courierId": "cou_001",
                    "trackingNumber": "SWF-2026-TEST"
                }
                """;

        Parcel parcel = new Parcel("prc_001", null, "SWF-2026-TEST", "CREATED", null, "Recipient", "0711111111", "Address");
        when(parcelRepository.findById("prc_001")).thenReturn(Optional.of(parcel));
        when(assignmentService.assign(eq("prc_001"), eq("cou_001"), any(), any()))
                .thenReturn(new AssignmentOutcome(new ParcelAssignment("prc_001", "cou_001", Instant.now(), "DISPATCH", "Accepted"), true));

        consumer.handleDispatchEvent(json);

        verify(assignmentService).assign("prc_001", "cou_001", "DISPATCH_SERVICE", "Courier accepted dispatch assignment");
        assertEquals("assigned", parcel.getStatus());
        verify(parcelRepository).saveAndFlush(parcel);
        verify(outboxEventService).saveEvent(eq("PARCEL"), eq("prc_001"), eq("PARCEL_ASSIGNED"), any());
        verify(eventPublisher).publishEvent(any(ParcelBookedApplicationEvent.class));
    }

    @Test
    void handleDispatchEvent_handlesMissingParcelGracefully() {
        String json = """
                {
                    "eventType": "COURIER_ACCEPTED",
                    "parcelId": "prc_missing",
                    "courierId": "cou_001"
                }
                """;

        when(parcelRepository.findById("prc_missing")).thenReturn(Optional.empty());

        consumer.handleDispatchEvent(json);

        verify(assignmentService).assign("prc_missing", "cou_001", "DISPATCH_SERVICE", "Courier accepted dispatch assignment");
        verify(parcelRepository, never()).saveAndFlush(any());
    }

    @Test
    void handleDispatchEvent_missingFieldsIgnored() {
        String json = """
                {
                    "eventType": "COURIER_ACCEPTED"
                }
                """;

        consumer.handleDispatchEvent(json);

        verifyNoInteractions(assignmentService);
        verifyNoInteractions(parcelRepository);
    }

    @Test
    void handleDispatchEvent_ignoresAcceptanceForALegacyUppercaseDeliveredParcel() {
        Parcel parcel = new Parcel("prc_done", null, "SWF-DONE", "DELIVERED", null, "Recipient", "0711111111", "Address");
        when(parcelRepository.findById("prc_done")).thenReturn(Optional.of(parcel));

        consumer.handleDispatchEvent("{\"parcelId\":\"prc_done\",\"courierId\":\"cou_001\"}");

        verifyNoInteractions(assignmentService);
        assertEquals("DELIVERED", parcel.getStatus());
    }

    @Test
    void handleDispatchEvent_deadLettersWhenTheParcelDoesNotExist() {
        when(parcelRepository.findById("prc_gone")).thenReturn(Optional.empty());
        when(assignmentService.assign(eq("prc_gone"), eq("cou_001"), any(), any()))
                .thenThrow(new com.swiftdrop.parcel.exception.ParcelNotFoundException("prc_gone"));

        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> consumer.handleDispatchEvent("{\"parcelId\":\"prc_gone\",\"courierId\":\"cou_001\"}"));
    }

    @Test
    void handleDispatchEvent_doesNotSwallowUnexpectedAssignmentFailures() {
        Parcel parcel = new Parcel("prc_002", null, "SWF-2", "CREATED", null, "Recipient", "0711111111", "Address");
        when(parcelRepository.findById("prc_002")).thenReturn(Optional.of(parcel));
        when(assignmentService.assign(eq("prc_002"), eq("cou_001"), any(), any()))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThrows(IllegalStateException.class,
                () -> consumer.handleDispatchEvent("{\"parcelId\":\"prc_002\",\"courierId\":\"cou_001\"}"));
        assertEquals("CREATED", parcel.getStatus());
        verifyNoInteractions(outboxEventService);
    }

    @Test
    void handleDispatchEvent_rejectsNullMessage() {
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> consumer.handleDispatchEvent(null));
    }

    // D41: a dispatcher's cancellation carries no courierId and used to be dropped.
    @Test
    void dispatchCancelledWithoutCourier_cancelsTheParcel() {
        String json = """
                {"eventId": "evt-1", "eventType": "DISPATCH_CANCELLED", "jobId": "job-1", "parcelId": "prc_001",
                 "trackingNumber": "SWF-2026-TEST", "status": "CANCELLED", "reason": "Cancelled by dispatcher"}
                """;
        Parcel parcel = new Parcel("prc_001", null, "SWF-2026-TEST", "CREATED", null, "Recipient", "0711111111", "Address");
        when(parcelRepository.findById("prc_001")).thenReturn(Optional.of(parcel));
        when(cancellationService.cancel("prc_001", "evt-1", "Cancelled by dispatcher")).thenReturn(true);

        consumer.handleDispatchEvent(json);

        verify(cancellationService).cancel("prc_001", "evt-1", "Cancelled by dispatcher");
        verifyNoInteractions(assignmentService);
    }

    @Test
    void dispatchCancelled_findsTheParcelByTrackingNumber() {
        String json = """
                {"eventId": "evt-2", "eventType": "DISPATCH_CANCELLED", "trackingNumber": "SWF-2026-TEST", "reason": ""}
                """;
        Parcel parcel = new Parcel("prc_001", null, "SWF-2026-TEST", "CREATED", null, "Recipient", "0711111111", "Address");
        when(parcelRepository.findByTrackingNumber("SWF-2026-TEST")).thenReturn(Optional.of(parcel));

        consumer.handleDispatchEvent(json);

        verify(cancellationService).cancel("prc_001", "evt-2", "");
    }

    @Test
    void dispatchCancelledForAnUnknownParcel_goesToTheDlq() {
        String json = """
                {"eventId": "evt-3", "eventType": "DISPATCH_CANCELLED", "parcelId": "missing", "trackingNumber": "SWF-NONE"}
                """;
        when(parcelRepository.findById("missing")).thenReturn(Optional.empty());
        when(parcelRepository.findByTrackingNumber("SWF-NONE")).thenReturn(Optional.empty());

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> consumer.handleDispatchEvent(json));
        verifyNoInteractions(cancellationService);
    }
}
