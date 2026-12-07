package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.entity.enums.VehicleType;
import com.swiftdrop.dispatch.repository.DispatchAssignmentRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AutoDispatchEngineTest {

    @Mock
    private DispatchJobRepository jobRepository;

    @Mock
    private DispatchAssignmentRepository assignmentRepository;

    @Mock
    private ProximityMatchingService proximityMatchingService;

    @Mock
    private DispatchJobService jobService;

    private AutoDispatchEngine autoDispatchEngine;
    private DispatchJob job;
    private UUID jobId;

    @BeforeEach
    void setUp() {
        autoDispatchEngine = new AutoDispatchEngine(jobRepository, assignmentRepository, proximityMatchingService,
                jobService, TransactionOperations.withoutTransaction());
        jobId = UUID.randomUUID();
        job = new DispatchJob();
        job.setId(jobId);
        job.setParcelId(UUID.randomUUID());
        job.setTrackingNumber("SD-AUTO-1");
        job.setPickupLatitude(new BigDecimal("6.9271"));
        job.setPickupLongitude(new BigDecimal("79.8612"));
        job.setRequiredVehicleType(VehicleType.MOTORCYCLE);
        job.setParcelWeightKg(new BigDecimal("2.00"));
        job.setStatus(DispatchStatus.PENDING_DISPATCH);
    }

    @Test
    @DisplayName("Expired offers are re-checked under the job lock and marked EXPIRED")
    void sweepsExpiredOffers() {
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setOfferExpiresAt(Instant.now().minus(10, ChronoUnit.SECONDS));
        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setDecision(AssignmentDecision.OFFERED);
        when(jobRepository.findExpiredOffers(any(), any(PageRequest.class))).thenReturn(List.of(job));
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(assignmentRepository.findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED))
                .thenReturn(Optional.of(assignment));

        assertThat(autoDispatchEngine.sweepExpiredOffers()).isEqualTo(1);

        assertThat(job.getStatus()).isEqualTo(DispatchStatus.EXPIRED);
        assertThat(assignment.getDecision()).isEqualTo(AssignmentDecision.EXPIRED);
        verify(jobRepository).save(job);
    }

    @Test
    @DisplayName("An offer accepted between the scan and the lock is not expired")
    void doesNotExpireAnOfferAcceptedMeanwhile() {
        DispatchJob scanned = new DispatchJob();
        scanned.setId(jobId);
        scanned.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        scanned.setOfferExpiresAt(Instant.now().minus(10, ChronoUnit.SECONDS));
        job.setStatus(DispatchStatus.ACCEPTED);
        when(jobRepository.findExpiredOffers(any(), any(PageRequest.class))).thenReturn(List.of(scanned));
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

        assertThat(autoDispatchEngine.sweepExpiredOffers()).isZero();
        assertThat(job.getStatus()).isEqualTo(DispatchStatus.ACCEPTED);
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("D40: an offer without an expiry counts as expired, so its courier is released")
    void expiresAnOfferWithoutAnExpiry() {
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setOfferExpiresAt(null);
        when(jobRepository.findExpiredOffers(any(), any(PageRequest.class))).thenReturn(List.of(job));
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(assignmentRepository.findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED))
                .thenReturn(Optional.empty());   // the old rows have no assignment row

        assertThat(autoDispatchEngine.sweepExpiredOffers()).isEqualTo(1);

        assertThat(job.getStatus()).isEqualTo(DispatchStatus.EXPIRED);
        verify(jobRepository).save(job);
    }

    @Test
    @DisplayName("D40: an offer still inside its window is left alone under the lock")
    void keepsAnOfferStillInsideItsWindow() {
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setOfferExpiresAt(Instant.now().plus(30, ChronoUnit.SECONDS));
        when(jobRepository.findExpiredOffers(any(), any(PageRequest.class))).thenReturn(List.of(job));
        when(jobRepository.findByIdForUpdate(jobId)).thenReturn(Optional.of(job));

        assertThat(autoDispatchEngine.sweepExpiredOffers()).isZero();

        assertThat(job.getStatus()).isEqualTo(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        verify(jobRepository, never()).save(any());
    }

    @Test
    @DisplayName("Located candidates are passed in rank order to the shared locked offer path")
    void offersThroughTheJobService() {
        CourierCandidateResponse near = candidate("11111111-1111-4111-8111-111111111111", "1.20");
        CourierCandidateResponse far = candidate("22222222-2222-4222-8222-222222222222", "4.80");
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        when(proximityMatchingService.findBestCandidates(any(), any(), any(), any(), any())).thenReturn(List.of(near, far));
        when(jobService.autoAssign(eq(jobId), anySet(), anyMap())).thenReturn(true);

        assertThat(autoDispatchEngine.autoAssignJob(jobId)).isTrue();

        verify(jobService).autoAssign(jobId,
                new java.util.LinkedHashSet<>(List.of(near.getCourierId(), far.getCourierId())),
                Map.of(near.getCourierId(), new BigDecimal("1.20"), far.getCourierId(), new BigDecimal("4.80")));
    }

    @Test
    @DisplayName("Without located couriers the job waits for a dispatcher")
    void noCandidatesLeavesTheJobAlone() {
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        when(proximityMatchingService.findBestCandidates(any(), any(), any(), any(), any())).thenReturn(Collections.emptyList());

        assertThat(autoDispatchEngine.autoAssignJob(jobId)).isFalse();
        verify(jobService, never()).autoAssign(any(), anySet(), anyMap());
    }

    @Test
    @DisplayName("Previously offered couriers are excluded")
    void excludesCouriersAlreadyOffered() {
        DispatchAssignment declined = new DispatchAssignment();
        declined.setCourierId("11111111-1111-4111-8111-111111111111");
        job.addAssignment(declined);
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        when(proximityMatchingService.findBestCandidates(any(), any(), any(), any(), eq(Set.of(declined.getCourierId()))))
                .thenReturn(Collections.emptyList());

        assertThat(autoDispatchEngine.autoAssignJob(jobId)).isFalse();
    }

    @Test
    @DisplayName("One failing job does not stop the rest of the batch")
    void batchContinuesAfterAFailure() {
        DispatchJob second = new DispatchJob();
        UUID secondId = UUID.randomUUID();
        second.setId(secondId);
        second.setStatus(DispatchStatus.PENDING_DISPATCH);
        second.setPickupLatitude(new BigDecimal("6.93"));
        second.setPickupLongitude(new BigDecimal("79.86"));
        when(jobRepository.findByStatusInAndPickupLatitudeIsNotNullAndPickupLongitudeIsNotNullOrderByCreatedAtAsc(any(), any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(job, second)));
        when(jobRepository.findById(jobId)).thenThrow(new IllegalStateException("database blip"));
        when(jobRepository.findById(secondId)).thenReturn(Optional.of(second));
        when(proximityMatchingService.findBestCandidates(any(), any(), any(), any(), any()))
                .thenReturn(List.of(candidate("33333333-3333-4333-8333-333333333333", "2.00")));
        when(jobService.autoAssign(eq(secondId), anySet(), anyMap())).thenReturn(true);

        assertThat(autoDispatchEngine.runAutoDispatchBatch()).isEqualTo(1);
    }

    @Test
    @DisplayName("D13: a job without a pickup pin is never auto-assigned")
    void noAutoAssignWithoutAPickupPin() {
        job.setPickupLatitude(null);
        job.setPickupLongitude(null);
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));

        assertThat(autoDispatchEngine.autoAssignJob(jobId)).isFalse();
        verify(proximityMatchingService, never()).findBestCandidates(any(), any(), any(), any(), any());
        verify(jobService, never()).autoAssign(any(), anySet(), anyMap());
    }

    private static CourierCandidateResponse candidate(String courierId, String distance) {
        return new CourierCandidateResponse(courierId, "Courier", "+94771234567", VehicleType.MOTORCYCLE,
                new BigDecimal(distance), 0, 4, 1.5);
    }
}
