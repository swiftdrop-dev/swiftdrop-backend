package com.swiftdrop.parcel.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.parcel.config.RabbitMqConfig;
import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.entity.ParcelAssignment;
import com.swiftdrop.parcel.entity.ParcelStatusHistory;
import com.swiftdrop.parcel.event.ParcelBookedApplicationEvent;
import com.swiftdrop.parcel.exception.ParcelNotFoundException;
import com.swiftdrop.parcel.repository.ParcelAssignmentRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryOtpChallengeRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryPhotoProofRepository;
import com.swiftdrop.parcel.repository.ParcelRepository;
import com.swiftdrop.parcel.repository.ParcelStatusHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** D41: a dispatcher's cancellation (no courier) cancels the parcel in parcel-service. */
@ExtendWith(MockitoExtension.class)
class DispatchCancellationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");

    @Mock private ParcelRepository parcelRepository;
    @Mock private ParcelAssignmentRepository assignmentRepository;
    @Mock private ParcelDeliveryOtpChallengeRepository otpChallengeRepository;
    @Mock private ParcelDeliveryPhotoProofRepository photoProofRepository;
    @Mock private ParcelStatusHistoryRepository historyRepository;
    @Mock private OutboxEventService outboxEventService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DispatchCancellationService service;

    @BeforeEach
    void setUp() {
        service = new DispatchCancellationService(parcelRepository, assignmentRepository, otpChallengeRepository,
                photoProofRepository, historyRepository, outboxEventService, objectMapper, eventPublisher,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private Parcel parcel(String status) {
        Parcel parcel = new Parcel("prc_001", null, "SWF-2026-TEST", status, null, "Recipient", "0711111111", "Address");
        parcel.setSenderId("cust-1");
        when(parcelRepository.findByIdForUpdate("prc_001")).thenReturn(Optional.of(parcel));
        return parcel;
    }

    @Test
    void createdParcel_isCancelledWithHistoryAndOneOutboxEventCarryingTheDispatchEventId() throws Exception {
        Parcel parcel = parcel("CREATED");
        when(assignmentRepository.findActiveByParcelIdForUpdate("prc_001")).thenReturn(Optional.empty());
        when(otpChallengeRepository.findUsableByParcelIdForUpdate("prc_001")).thenReturn(List.of());

        assertTrue(service.cancel("prc_001", "evt-1", "Cancelled by dispatcher"));

        assertEquals("cancelled", parcel.getStatus());
        verify(parcelRepository).saveAndFlush(parcel);
        ArgumentCaptor<ParcelStatusHistory> history = ArgumentCaptor.forClass(ParcelStatusHistory.class);
        verify(historyRepository).saveAndFlush(history.capture());
        assertEquals("CREATED", history.getValue().getPreviousStatus());
        assertEquals("cancelled", history.getValue().getNewStatus());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(outboxEventService).saveEvent(eq("PARCEL"), eq("prc_001"), eq("PARCEL_CANCELLED"), payload.capture());
        Map<?, ?> event = objectMapper.readValue(payload.getValue(), Map.class);
        assertEquals("evt-1", event.get("eventId"));
        assertEquals("cancelled", event.get("status"));
        assertEquals("SWF-2026-TEST", event.get("trackingNumber"));
        assertEquals("cust-1", event.get("customerId"));
        verify(eventPublisher).publishEvent(any(ParcelBookedApplicationEvent.class));
    }

    @Test
    void assignedParcel_closesTheActiveAssignmentAndInvalidatesProofs() {
        parcel("assigned");
        ParcelAssignment active = spy(new ParcelAssignment("prc_001", "cou-1", NOW.minusSeconds(600), "DISPATCH_SERVICE", "accepted"));
        doReturn(7L).when(active).getId();
        when(assignmentRepository.findActiveByParcelIdForUpdate("prc_001")).thenReturn(Optional.of(active));
        when(otpChallengeRepository.findUsableByParcelIdForUpdate("prc_001")).thenReturn(List.of());

        assertTrue(service.cancel("prc_001", "evt-1", "reason"));

        assertEquals(NOW, active.getUnassignedAt());
        verify(photoProofRepository).invalidateUnconsumedByAssignmentId(7L, NOW);
        verify(assignmentRepository).saveAndFlush(active);
    }

    @ParameterizedTest
    @ValueSource(strings = {"delivered", "cancelled", "returned", "DELIVERED"})
    void terminalParcel_isLeftAlone_soAReplayChangesNothing(String status) {
        Parcel parcel = parcel(status);

        assertFalse(service.cancel("prc_001", "evt-1", "reason"));

        assertEquals(status, parcel.getStatus());
        verify(parcelRepository, never()).saveAndFlush(any());
        verifyNoInteractions(historyRepository, outboxEventService, eventPublisher, assignmentRepository);
    }

    @Test
    void unknownParcel_throws() {
        when(parcelRepository.findByIdForUpdate("nope")).thenReturn(Optional.empty());
        assertThrows(ParcelNotFoundException.class, () -> service.cancel("nope", "evt", null));
    }

    @Test
    void theDispatchEventsQueueReceivesDispatcherCancellations() {
        RabbitMqConfig config = new RabbitMqConfig();
        var binding = config.dispatchCancelledBinding();
        assertEquals(RabbitMqConfig.DISPATCH_EVENTS_QUEUE, binding.getDestination());
        // dispatch-service publishes DispatchJobCancelledEvent as "dispatch." + type.toLowerCase()
        assertEquals("dispatch." + "DispatchJobCancelledEvent".toLowerCase(), binding.getRoutingKey());
    }
}
