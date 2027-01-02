package com.swiftdrop.dispatch.service;

import org.springframework.data.domain.Page;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.repository.DispatchAssignmentRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Expires unanswered offers and offers unassigned jobs to the nearest located courier.
 *
 * <p>Each job is handled in its own transaction, so one conflict or failure does not undo the
 * rest of the batch. Auto-dispatch only considers couriers with a fresh reported location; when
 * no courier has reported one, jobs wait for a dispatcher.
 */
@Service
public class AutoDispatchEngine {

    private static final Logger log = LoggerFactory.getLogger(AutoDispatchEngine.class);
    private static final List<DispatchStatus> UNASSIGNED = List.of(
            DispatchStatus.PENDING_DISPATCH, DispatchStatus.DECLINED, DispatchStatus.EXPIRED);

    private static final int BATCH_SIZE = 20;

    private final DispatchJobRepository jobRepository;
    private final DispatchAssignmentRepository assignmentRepository;
    private final ProximityMatchingService proximityMatchingService;
    private final DispatchJobService jobService;
    private final TransactionOperations transactions;
    /** Page of waiting jobs the next run looks at; only the single scheduler thread uses it. */
    private volatile int nextPage;

    @Autowired
    public AutoDispatchEngine(DispatchJobRepository jobRepository,
                              DispatchAssignmentRepository assignmentRepository,
                              ProximityMatchingService proximityMatchingService,
                              DispatchJobService jobService,
                              PlatformTransactionManager transactionManager) {
        this(jobRepository, assignmentRepository, proximityMatchingService, jobService,
                requiresNew(transactionManager));
    }

    AutoDispatchEngine(DispatchJobRepository jobRepository,
                       DispatchAssignmentRepository assignmentRepository,
                       ProximityMatchingService proximityMatchingService,
                       DispatchJobService jobService,
                       TransactionOperations transactions) {
        this.jobRepository = jobRepository;
        this.assignmentRepository = assignmentRepository;
        this.proximityMatchingService = proximityMatchingService;
        this.jobService = jobService;
        this.transactions = transactions;
    }

    private static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    @Scheduled(fixedDelay = 15000)
    public void sweepExpiredOffersAndAutoDispatch() {
        sweepExpiredOffers();
        runAutoDispatchBatch();
    }

    /** @return the number of offers that expired */
    public int sweepExpiredOffers() {
        Instant now = Instant.now();
        List<UUID> expired = jobRepository.findExpiredOffers(now, PageRequest.of(0, 50)).stream()
                .map(DispatchJob::getId)
                .toList();
        int count = 0;
        for (UUID jobId : expired) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(status -> expireOffer(jobId, now)))) {
                    count++;
                }
            } catch (RuntimeException ex) {
                log.warn("Could not expire offer for dispatch job {}: {}", jobId, ex.getMessage());
            }
        }
        return count;
    }

    /**
     * Re-checks under the job lock, so an offer accepted in the meantime is left alone. An offer without an
     * expiry counts as expired (D40): every offer made today has a 60 s window, so a missing one is old data that
     * would otherwise hold its courier out of every candidate list forever.
     */
    boolean expireOffer(UUID jobId, Instant now) {
        DispatchJob job = jobRepository.findByIdForUpdate(jobId).orElse(null);
        if (job == null || job.getStatus() != DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE
                || (job.getOfferExpiresAt() != null && !job.getOfferExpiresAt().isBefore(now))) {
            return false;
        }
        job.setStatus(DispatchStatus.EXPIRED);
        assignmentRepository
                .findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(job.getId(), AssignmentDecision.OFFERED)
                .ifPresent(assignment -> {
                    assignment.setDecision(AssignmentDecision.EXPIRED);
                    assignment.setDecisionReason("Offer timed out after " + DispatchJobService.OFFER_TTL_SECONDS + " seconds");
                    assignment.setRespondedAt(now);
                    assignmentRepository.save(assignment);
                });
        jobRepository.save(job);
        log.info("Assignment offer expired for job {}", job.getId());
        return true;
    }

    /** @return the number of jobs offered to a courier */
    public int runAutoDispatchBatch() {
        Page<DispatchJob> batch = jobRepository
                .findByStatusInAndPickupLatitudeIsNotNullAndPickupLongitudeIsNotNullOrderByCreatedAtAsc(
                        UNASSIGNED, PageRequest.of(nextPage, BATCH_SIZE));
        // Move on each run, back to the oldest after the last page, so jobs no courier can take never block the rest.
        nextPage = batch.hasNext() ? nextPage + 1 : 0;
        List<UUID> jobIds = batch.getContent().stream().map(DispatchJob::getId).toList();
        int dispatched = 0;
        for (UUID jobId : jobIds) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(status -> autoAssignJob(jobId)))) {
                    dispatched++;
                }
            } catch (RuntimeException ex) {
                log.warn("Auto-dispatch skipped job {}: {}", jobId, ex.getMessage());
            }
        }
        return dispatched;
    }

    boolean autoAssignJob(UUID jobId) {
        DispatchJob job = jobRepository.findById(jobId).orElse(null);
        if (job == null || !UNASSIGNED.contains(job.getStatus())) {
            return false;
        }
        if (job.getPickupLatitude() == null || job.getPickupLongitude() == null) {
            // D13: without a pickup pin there is no distance to rank by; a dispatcher assigns it from the zone.
            return false;
        }
        Set<String> excluded = new HashSet<>();
        for (DispatchAssignment previous : job.getAssignments()) {
            excluded.add(previous.getCourierId());
        }
        List<CourierCandidateResponse> candidates = proximityMatchingService.findBestCandidates(
                job.getPickupLatitude(),
                job.getPickupLongitude(),
                job.getRequiredVehicleType(),
                job.getParcelWeightKg(),
                excluded);
        if (candidates.isEmpty()) {
            log.debug("No located couriers for auto-dispatch of job {}", jobId);
            return false;
        }
        Set<String> ranked = new LinkedHashSet<>();
        Map<String, BigDecimal> distances = new HashMap<>();
        for (CourierCandidateResponse candidate : candidates) {
            ranked.add(candidate.getCourierId());
            distances.put(candidate.getCourierId(), candidate.getDistanceKm());
        }
        return jobService.autoAssign(jobId, ranked, distances);
    }
}
