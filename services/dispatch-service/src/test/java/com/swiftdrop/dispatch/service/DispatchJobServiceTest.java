package com.swiftdrop.dispatch.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.request.CourierOfferDecisionRequest;
import com.swiftdrop.dispatch.dto.request.CreateDispatchJobRequest;
import com.swiftdrop.dispatch.dto.request.ManualAssignCourierRequest;
import com.swiftdrop.dispatch.dto.response.DispatchJobResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchPriority;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.entity.enums.VehicleType;
import com.swiftdrop.dispatch.exception.AssignmentConflictException;
import com.swiftdrop.dispatch.exception.CourierDirectoryUnavailableException;
import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import com.swiftdrop.dispatch.mapper.DispatchMapper;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchAssignmentRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DispatchJobServiceTest {

    @Mock
    private DispatchJobRepository jobRepository;

    @Mock
    private DispatchAssignmentRepository assignmentRepository;

    @Mock
    private DispatchZoneRepository zoneRepository;

    @Mock
    private CourierStatusCacheRepository courierCacheRepository;

    @Mock
    private ProximityMatchingService proximityMatchingService;

    @Mock
    private OutboxEventService outboxEventService;

    @Mock
    private CourierDirectoryClient courierDirectoryClient;

    @Spy
    private DispatchMapper dispatchMapper = new DispatchMapper();

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private DispatchJobService jobService;

    private UUID jobId;
    private UUID parcelId;
    private String courierId;
    private UUID dispatcherId;

    @BeforeEach
    void setUp() {
        jobId = UUID.randomUUID();
        parcelId = UUID.randomUUID();
        courierId = "42c7e74e-3bf3-45fb-8423-6818000b32bf";
        dispatcherId = UUID.randomUUID();
    }

    @Test
    @DisplayName("Should successfully create dispatch job in PENDING_DISPATCH status")
    void testCreateJob_Success() {
        CreateDispatchJobRequest request = new CreateDispatchJobRequest();
        request.setParcelId(parcelId);
        request.setTrackingNumber("SD-2026-9999");
        request.setMerchantId(UUID.randomUUID());
        request.setPickupStreetAddress("123 Main St");
        request.setPickupCity("Colombo");
        request.setPickupLatitude(new BigDecimal("6.9271"));
        request.setPickupLongitude(new BigDecimal("79.8612"));
        request.setDeliveryStreetAddress("456 Galle Rd");
        request.setDeliveryCity("Colombo");
        request.setDeliveryLatitude(new BigDecimal("6.9100"));
        request.setDeliveryLongitude(new BigDecimal("79.8500"));
        request.setParcelWeightKg(new BigDecimal("1.50"));
        request.setRequiredVehicleType(VehicleType.MOTORCYCLE);
        request.setPriority(DispatchPriority.STANDARD);

        when(jobRepository.existsByParcelId(parcelId)).thenReturn(false);
        when(jobRepository.save(any(DispatchJob.class))).thenAnswer(i -> {
            DispatchJob j = i.getArgument(0);
            j.setId(jobId);
            return j;
        });

        DispatchJobResponse response = jobService.createJob(request);

        assertThat(response).isNotNull();
        assertThat(response.getId()).isEqualTo(jobId);
        assertThat(response.getStatus()).isEqualTo(DispatchStatus.PENDING_DISPATCH);
        verify(outboxEventService).publishEvent(eq("DispatchJob"), eq(jobId.toString()), eq("DispatchJobCreatedEvent"), any());
    }

    @Test
    @DisplayName("Should manually assign courier and set 60s offer expiration")
    void testManualAssign_Success() {
        DispatchJob job = new DispatchJob();
        job.setId(jobId);
        job.setParcelId(parcelId);
        job.setTrackingNumber("SD-123");
        job.setPickupLatitude(new BigDecimal("6.9271"));
        job.setPickupLongitude(new BigDecimal("79.8612"));
        job.setStatus(DispatchStatus.PENDING_DISPATCH);

        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(courierDirectoryClient.requireEligible(courierId)).thenReturn(linked(courierId));
        when(courierCacheRepository.findByCourierIdForUpdate(courierId)).thenReturn(Optional.of(assignableCourier(courierId)));
        when(jobRepository.save(any(DispatchJob.class))).thenAnswer(i -> i.getArgument(0));

        ManualAssignCourierRequest request = new ManualAssignCourierRequest(courierId, "Urgent pickup request");

        DispatchJobResponse response = jobService.manualAssignCourier(jobId, request, dispatcherId);

        assertThat(response.getStatus()).isEqualTo(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        assertThat(response.getCourierId()).isEqualTo(courierId);
        assertThat(response.getOfferExpiresAt()).isAfter(Instant.now());
        verify(outboxEventService).publishEvent(eq("DispatchJob"), eq(jobId.toString()), eq("DispatchJobAssignedEvent"), any());
    }

    @Test
    @DisplayName("Directory availability is authoritative and refreshes a stale projection")
    void testManualAssign_RefreshesStaleProjection() {
        DispatchJob job = pendingJob();
        CourierStatusCache courier = assignableCourier(courierId);
        courier.setIsAvailable(false);
        courier.setIsOnline(false);

        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(courierDirectoryClient.requireEligible("cou_001")).thenReturn(linked(courierId));
        when(courierCacheRepository.findByCourierIdForUpdate(courierId)).thenReturn(Optional.of(courier));
        when(jobRepository.save(any(DispatchJob.class))).thenAnswer(i -> i.getArgument(0));

        DispatchJobResponse response = jobService.manualAssignCourier(
                jobId, new ManualAssignCourierRequest("cou_001", "offer"), dispatcherId);

        assertThat(response.getCourierId()).isEqualTo(courierId);
        assertThat(courier.getIsAvailable()).isTrue();
        assertThat(courier.getCourierName()).isEqualTo("Nimal Senanayake");
        verify(courierCacheRepository).insertIfAbsent(courierId, "Nimal Senanayake", "076-9876543", "MOTORCYCLE", true);
    }

    @Test
    @DisplayName("Should reject assignment when the job is no longer awaiting an offer")
    void testManualAssign_Conflict() {
        DispatchJob job = pendingJob();
        job.setStatus(DispatchStatus.ACCEPTED);
        job.setCourierId("cou_other");

        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

        ManualAssignCourierRequest request = new ManualAssignCourierRequest(courierId, "Late offer");

        assertThatThrownBy(() -> jobService.manualAssignCourier(jobId, request, dispatcherId))
                .isInstanceOf(InvalidDispatchStateException.class)
                .hasMessageContaining("Cannot assign courier when job status is: ACCEPTED");
        verify(courierCacheRepository, never()).findByCourierIdForUpdate(any());
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should reject an offer when the courier directory does not confirm the courier")
    void testManualAssign_DirectoryRejectsCourier() {
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(pendingJob()));
        doThrow(new InvalidDispatchStateException("Courier is not eligible for assignment"))
                .when(courierDirectoryClient).requireEligible(courierId);

        assertThatThrownBy(() -> jobService.manualAssignCourier(jobId, new ManualAssignCourierRequest(courierId, "offer"), dispatcherId))
                .isInstanceOf(InvalidDispatchStateException.class)
                .hasMessage("Courier is not eligible for assignment");
        verify(courierCacheRepository, never()).findByCourierIdForUpdate(any());
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should leave the job unchanged when the courier directory is unavailable")
    void testManualAssign_DirectoryUnavailable() {
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(pendingJob()));
        doThrow(new CourierDirectoryUnavailableException("Courier directory is unavailable"))
                .when(courierDirectoryClient).requireEligible(courierId);

        assertThatThrownBy(() -> jobService.manualAssignCourier(jobId, new ManualAssignCourierRequest(courierId, "offer"), dispatcherId))
                .isInstanceOf(CourierDirectoryUnavailableException.class)
                .hasMessage("Courier directory is unavailable");
        verify(courierCacheRepository, never()).findByCourierIdForUpdate(any());
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should reject an offer when the courier has no dispatch status row")
    void testManualAssign_MissingCache() {
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(pendingJob()));
        when(courierDirectoryClient.requireEligible(courierId)).thenReturn(linked(courierId));
        when(courierCacheRepository.findByCourierIdForUpdate(courierId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> jobService.manualAssignCourier(jobId, new ManualAssignCourierRequest(courierId, "offer"), dispatcherId))
                .isInstanceOf(InvalidDispatchStateException.class)
                .hasMessage("Courier is not eligible for assignment");
        verify(courierCacheRepository).insertIfAbsent(eq(courierId), any(), any(), any(), eq(true));
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should reject an offer when the courier already has a pending offer")
    void testManualAssign_ConflictingCourier() {
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(pendingJob()));
        when(courierDirectoryClient.requireEligible(courierId)).thenReturn(linked(courierId));
        when(courierCacheRepository.findByCourierIdForUpdate(courierId)).thenReturn(Optional.of(assignableCourier(courierId)));
        when(jobRepository.existsByCourierIdAndStatusInAndIdNot(eq(courierId), any(), eq(jobId))).thenReturn(true);

        assertThatThrownBy(() -> jobService.manualAssignCourier(jobId, new ManualAssignCourierRequest(courierId, "offer"), dispatcherId))
                .isInstanceOf(AssignmentConflictException.class)
                .hasMessage("Courier already has a pending offer");
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should accept offer within TTL and update courier active deliveries count")
    void testHandleCourierDecision_Accept() {
        DispatchJob job = new DispatchJob();
        job.setId(jobId);
        job.setParcelId(parcelId);
        job.setTrackingNumber("SD-123");
        job.setCourierId(courierId);
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setOfferExpiresAt(Instant.now().plus(60, ChronoUnit.SECONDS));

        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setCourierId(courierId);
        assignment.setDecision(AssignmentDecision.OFFERED);

        CourierStatusCache courier = new CourierStatusCache();
        courier.setCourierId(courierId);
        courier.setActiveDeliveriesCount(0);

        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(assignmentRepository.findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED))
                .thenReturn(Optional.of(assignment));
        when(courierCacheRepository.findById(courierId)).thenReturn(Optional.of(courier));
        when(jobRepository.saveAndFlush(any(DispatchJob.class))).thenAnswer(i -> i.getArgument(0));
        when(jobRepository.countByCourierIdAndStatusIn(eq(courierId), any())).thenReturn(1L);

        CourierOfferDecisionRequest decisionRequest = new CourierOfferDecisionRequest(true, null);
        DispatchJobResponse response = jobService.handleCourierDecision(jobId, courierId, decisionRequest);

        assertThat(response.getStatus()).isEqualTo(DispatchStatus.ACCEPTED);
        assertThat(courier.getActiveDeliveriesCount()).isEqualTo(1);
        verify(outboxEventService).publishEvent(eq("DispatchJob"), eq(jobId.toString()), eq("DispatchJobAcceptedEvent"), any());
    }

    @Test
    @DisplayName("Should decline offer and transition to DECLINED")
    void testHandleCourierDecision_Decline() {
        DispatchJob job = new DispatchJob();
        job.setId(jobId);
        job.setParcelId(parcelId);
        job.setTrackingNumber("SD-123");
        job.setCourierId(courierId);
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setOfferExpiresAt(Instant.now().plus(60, ChronoUnit.SECONDS));

        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setCourierId(courierId);
        assignment.setDecision(AssignmentDecision.OFFERED);

        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(assignmentRepository.findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED))
                .thenReturn(Optional.of(assignment));
        when(jobRepository.save(any(DispatchJob.class))).thenAnswer(i -> i.getArgument(0));

        CourierOfferDecisionRequest decisionRequest = new CourierOfferDecisionRequest(false, "Traffic congestion");
        DispatchJobResponse response = jobService.handleCourierDecision(jobId, courierId, decisionRequest);

        assertThat(response.getStatus()).isEqualTo(DispatchStatus.DECLINED);
        verify(outboxEventService).publishEvent(eq("DispatchJob"), eq(jobId.toString()), eq("DispatchJobDeclinedEvent"), any());
    }

    private DispatchJob pendingJob() {
        DispatchJob job = new DispatchJob();
        job.setId(jobId);
        job.setParcelId(parcelId);
        job.setTrackingNumber("SD-123");
        job.setPickupLatitude(new BigDecimal("6.9271"));
        job.setPickupLongitude(new BigDecimal("79.8612"));
        job.setStatus(DispatchStatus.PENDING_DISPATCH);
        return job;
    }

    private CourierStatusCache assignableCourier(String id) {
        CourierStatusCache courier = new CourierStatusCache();
        courier.setCourierId(id);
        courier.setIsOnline(true);
        courier.setIsAvailable(true);
        return courier;
    }

    private static CourierSnapshot linked(String userId) {
        return new CourierSnapshot("cou_001", true, userId, "Nimal Senanayake", "076-9876543", "MOTORCYCLE", 4.92);
    }
}
