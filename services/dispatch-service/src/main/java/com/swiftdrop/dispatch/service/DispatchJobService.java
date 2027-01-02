package com.swiftdrop.dispatch.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.request.CourierOfferDecisionRequest;
import com.swiftdrop.dispatch.dto.request.CreateDispatchJobRequest;
import com.swiftdrop.dispatch.dto.request.ManualAssignCourierRequest;
import com.swiftdrop.dispatch.dto.response.DispatchJobResponse;
import com.swiftdrop.dispatch.dto.response.DispatchJobSummaryResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.entity.enums.DispatchType;
import com.swiftdrop.dispatch.exception.AssignmentConflictException;
import com.swiftdrop.dispatch.exception.CourierDirectoryUnavailableException;
import com.swiftdrop.dispatch.exception.DuplicateResourceException;
import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import com.swiftdrop.dispatch.exception.ResourceNotFoundException;
import com.swiftdrop.dispatch.mapper.DispatchMapper;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchAssignmentRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class DispatchJobService {

    private static final Logger log = LoggerFactory.getLogger(DispatchJobService.class);
    static final long OFFER_TTL_SECONDS = 60; // 60s offer window
    static final List<DispatchStatus> ACTIVE_ASSIGNMENTS = List.of(
            DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE,
            DispatchStatus.ACCEPTED,
            DispatchStatus.IN_PROGRESS
    );
    /** Jobs a courier is carrying; they count against the courier's capacity. */
    static final List<DispatchStatus> CARRYING = List.of(DispatchStatus.ACCEPTED, DispatchStatus.IN_PROGRESS);
    /** Matches the courier_status_cache.max_capacity column default. */
    static final int DEFAULT_MAX_CAPACITY = 4;

    private final DispatchJobRepository jobRepository;
    private final DispatchAssignmentRepository assignmentRepository;
    private final DispatchZoneRepository zoneRepository;
    private final CourierStatusCacheRepository courierCacheRepository;
    private final ProximityMatchingService proximityMatchingService;
    private final OutboxEventService outboxEventService;
    private final DispatchMapper dispatchMapper;
    private final ObjectMapper objectMapper;
    private final CourierDirectoryClient courierDirectoryClient;

    public DispatchJobService(DispatchJobRepository jobRepository,
                              DispatchAssignmentRepository assignmentRepository,
                              DispatchZoneRepository zoneRepository,
                              CourierStatusCacheRepository courierCacheRepository,
                              ProximityMatchingService proximityMatchingService,
                              OutboxEventService outboxEventService,
                              DispatchMapper dispatchMapper,
                              ObjectMapper objectMapper,
                              CourierDirectoryClient courierDirectoryClient) {
        this.jobRepository = jobRepository;
        this.assignmentRepository = assignmentRepository;
        this.zoneRepository = zoneRepository;
        this.courierCacheRepository = courierCacheRepository;
        this.proximityMatchingService = proximityMatchingService;
        this.outboxEventService = outboxEventService;
        this.dispatchMapper = dispatchMapper;
        this.objectMapper = objectMapper;
        this.courierDirectoryClient = courierDirectoryClient;
    }

    @Transactional
    public DispatchJobResponse createJob(CreateDispatchJobRequest request) {
        if (jobRepository.existsByParcelId(request.getParcelId())) {
            throw new DuplicateResourceException("Dispatch job already exists for parcel: " + request.getParcelId());
        }

        DispatchJob job = new DispatchJob();
        job.setParcelId(request.getParcelId());
        job.setTrackingNumber(request.getTrackingNumber());
        job.setMerchantId(request.getMerchantId());
        job.setPickupStreetAddress(request.getPickupStreetAddress());
        job.setPickupCity(request.getPickupCity());
        job.setPickupLatitude(request.getPickupLatitude());
        job.setPickupLongitude(request.getPickupLongitude());
        job.setDeliveryStreetAddress(request.getDeliveryStreetAddress());
        job.setDeliveryCity(request.getDeliveryCity());
        job.setDeliveryLatitude(request.getDeliveryLatitude());
        job.setDeliveryLongitude(request.getDeliveryLongitude());
        job.setParcelWeightKg(request.getParcelWeightKg());
        job.setTotalFee(request.getTotalFee());
        job.setRequiredVehicleType(request.getRequiredVehicleType());
        job.setPriority(request.getPriority());
        job.setDispatchType(DispatchType.MANUAL);
        job.setStatus(DispatchStatus.PENDING_DISPATCH);

        String zoneCode = request.getZoneCode() == null || request.getZoneCode().isBlank()
                ? null : request.getZoneCode().trim();
        job.setZoneCode(zoneCode);
        if (zoneCode != null) {
            zoneRepository.findByZoneCode(zoneCode).ifPresent(job::setZone);
        }

        DispatchJob saved = jobRepository.save(job);

        outboxEventService.publishEvent(
                "DispatchJob",
                saved.getId().toString(),
                "DispatchJobCreatedEvent",
                toJson(Map.of(
                        "jobId", saved.getId(),
                        "parcelId", saved.getParcelId(),
                        "trackingNumber", saved.getTrackingNumber(),
                        "status", saved.getStatus()
                ))
        );

        log.info("Created dispatch job [id={}, trackingNumber={}]", saved.getId(), saved.getTrackingNumber());
        return dispatchMapper.toJobResponse(saved);
    }

    @Transactional
    public DispatchJobResponse manualAssignCourier(UUID jobId, ManualAssignCourierRequest request, UUID dispatcherId) {
        DispatchJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch job not found: " + jobId));
        requireAssignable(job);
        CourierSnapshot courier = courierDirectoryClient.requireEligible(request.getCourierId());
        DispatchJob saved = offer(job, courier, DispatchType.MANUAL, dispatcherId, request.getDispatcherNotes(), null);
        return dispatchMapper.toJobResponse(saved);
    }

    /**
     * Offers one unassigned job to the best located candidate. Runs in the caller's transaction;
     * the scheduler gives each job its own transaction so one conflict does not undo the batch.
     *
     * @return true when an offer was made
     */
    @Transactional
    public boolean autoAssign(UUID jobId, Set<String> rankedCourierIds, Map<String, BigDecimal> distances) {
        DispatchJob job = jobRepository.findByIdForUpdate(jobId).orElse(null);
        if (job == null || !isUnassigned(job.getStatus())) {
            return false;
        }
        for (String courierId : rankedCourierIds) {
            CourierSnapshot courier;
            try {
                courier = courierDirectoryClient.requireEligible(courierId);
            } catch (InvalidDispatchStateException | CourierDirectoryUnavailableException ex) {
                log.info("Skipping auto-dispatch candidate {} for job {}: {}", courierId, jobId, ex.getMessage());
                continue;
            }
            if (!canTakeOffer(courier.userId(), jobId)) {
                continue;
            }
            BigDecimal distance = distances.get(courierId);
            offer(job, courier, DispatchType.AUTOMATED, null,
                    "Auto-dispatched by proximity. Distance: " + distance + " km", distance);
            return true;
        }
        return false;
    }

    private void requireAssignable(DispatchJob job) {
        if (!isUnassigned(job.getStatus())) {
            throw new InvalidDispatchStateException("Cannot assign courier when job status is: " + job.getStatus());
        }
    }

    private static boolean isUnassigned(DispatchStatus status) {
        return status == DispatchStatus.PENDING_DISPATCH
                || status == DispatchStatus.DECLINED
                || status == DispatchStatus.EXPIRED;
    }

    /** Non-locking pre-check used to skip busy couriers; {@link #offer} re-checks under the lock. */
    private boolean canTakeOffer(String courierId, UUID jobId) {
        if (jobRepository.existsByCourierIdAndStatusInAndIdNot(
                courierId, List.of(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE), jobId)) {
            return false;
        }
        int capacity = courierCacheRepository.findMaxCapacity(courierId).orElse(DEFAULT_MAX_CAPACITY);
        return jobRepository.countByCourierIdAndStatusIn(courierId, CARRYING) < capacity;
    }

    private static int capacityOf(CourierStatusCache courier) {
        return courier.getMaxCapacity() != null ? courier.getMaxCapacity() : DEFAULT_MAX_CAPACITY;
    }

    /**
     * Records an offer of a locked job to a directory courier.
     *
     * <p>The courier is stored by Auth user id. Lock order is job row, then the courier's projection
     * row, in every path. A courier may hold one pending offer at a time and may carry jobs up to
     * its capacity.
     */
    private DispatchJob offer(DispatchJob job, CourierSnapshot directoryCourier, DispatchType type,
                              UUID assignedBy, String notes, BigDecimal offeredDistance) {
        String courierId = directoryCourier.userId();
        courierCacheRepository.insertIfAbsent(
                courierId,
                directoryCourier.name() != null ? directoryCourier.name() : courierId,
                directoryCourier.phone() != null ? directoryCourier.phone() : "",
                ProximityMatchingService.capabilityOf(directoryCourier.vehicleType()).name(),
                true);
        CourierStatusCache courier = courierCacheRepository.findByCourierIdForUpdate(courierId)
                .orElseThrow(() -> new InvalidDispatchStateException("Courier is not eligible for assignment"));
        refreshProjection(courier, directoryCourier);

        if (jobRepository.existsByCourierIdAndStatusInAndIdNot(
                courierId, List.of(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE), job.getId())) {
            throw new AssignmentConflictException("Courier already has a pending offer");
        }
        long carrying = jobRepository.countByCourierIdAndStatusIn(courierId, CARRYING);
        if (carrying >= capacityOf(courier)) {
            throw new AssignmentConflictException("Courier is at delivery capacity");
        }

        if (offeredDistance == null && courier.getCurrentLatitude() != null && courier.getCurrentLongitude() != null
                && !proximityMatchingService.isStaleLocation(courier)
                && job.getPickupLatitude() != null && job.getPickupLongitude() != null) {
            double distance = proximityMatchingService.calculateHaversineDistanceKm(
                    job.getPickupLatitude().doubleValue(), job.getPickupLongitude().doubleValue(),
                    courier.getCurrentLatitude().doubleValue(), courier.getCurrentLongitude().doubleValue());
            offeredDistance = BigDecimal.valueOf(distance).setScale(2, RoundingMode.HALF_UP);
        }

        Instant now = Instant.now();
        Instant expiresAt = now.plus(OFFER_TTL_SECONDS, ChronoUnit.SECONDS);
        job.setCourierId(courierId);
        job.setAssignedBy(assignedBy);
        job.setAssignedAt(now);
        job.setOfferExpiresAt(expiresAt);
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        job.setDispatchType(type);
        job.setDispatcherNotes(notes);

        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setCourierId(courierId);
        assignment.setAttemptNumber(job.getAssignments().size() + 1);
        assignment.setDecision(AssignmentDecision.OFFERED);
        assignment.setOfferedDistanceKm(offeredDistance);
        assignment.setOfferedAt(now);
        job.addAssignment(assignment);

        DispatchJob saved = jobRepository.save(job);

        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", "DISPATCH_ASSIGNED");
        event.put("eventVersion", "1.0");
        event.put("occurredAt", now.toString());
        event.put("jobId", saved.getId());
        event.put("parcelId", saved.getParcelId());
        event.put("courierId", courierId);
        event.put("trackingNumber", saved.getTrackingNumber());
        event.put("offerExpiresAt", expiresAt.toString());
        event.put("dispatchType", type.name());
        event.put("status", "ASSIGNED_PENDING_ACCEPTANCE");
        outboxEventService.publishEvent("DispatchJob", saved.getId().toString(), "DispatchJobAssignedEvent", toJson(event));

        log.info("Offered dispatch job {} to courier {} [type={}, expiresInSeconds={}]",
                saved.getId(), courierId, type, OFFER_TTL_SECONDS);
        return saved;
    }

    private void refreshProjection(CourierStatusCache courier, CourierSnapshot directoryCourier) {
        if (directoryCourier.name() != null) {
            courier.setCourierName(directoryCourier.name());
        }
        if (directoryCourier.phone() != null) {
            courier.setCourierPhone(directoryCourier.phone());
        }
        courier.setVehicleType(ProximityMatchingService.capabilityOf(directoryCourier.vehicleType()));
        courier.setIsAvailable(Boolean.TRUE.equals(directoryCourier.available()));
        courier.setIsOnline(Boolean.TRUE.equals(directoryCourier.available()));
        courier.setLastSyncAt(Instant.now());
        courierCacheRepository.save(courier);
    }

    private void revokeOpenOffer(UUID jobId, String reason, Instant now) {
        assignmentRepository
                .findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED)
                .ifPresent(offer -> {
                    offer.setDecision(AssignmentDecision.REVOKED);
                    offer.setDecisionReason(reason);
                    offer.setRespondedAt(now);
                    assignmentRepository.save(offer);
                });
    }

    /** Keeps the projection's load in step with the jobs the courier is carrying. */
    private void syncCarryingCount(String courierId) {
        courierCacheRepository.findById(courierId).ifPresent(cache -> {
            cache.setActiveDeliveriesCount((int) jobRepository.countByCourierIdAndStatusIn(courierId, CARRYING));
            courierCacheRepository.save(cache);
        });
    }

    // An expired offer is recorded and then refused: the refusal must not roll the EXPIRED status back.
    @Transactional(noRollbackFor = InvalidDispatchStateException.class)
    public DispatchJobResponse handleCourierDecision(UUID jobId, String courierId, CourierOfferDecisionRequest request) {
        DispatchJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch job not found: " + jobId));

        // Idempotency check: if courier re-submits matching decision, safely return current state
        if (Boolean.TRUE.equals(request.getAccept()) && job.getStatus() == DispatchStatus.ACCEPTED
                && courierId.equals(job.getCourierId())) {
            log.info("Dispatch job {} already accepted by courier {}, returning existing job", jobId, courierId);
            return dispatchMapper.toJobResponse(job);
        }
        if (Boolean.FALSE.equals(request.getAccept()) && job.getStatus() == DispatchStatus.DECLINED
                && courierId.equals(job.getCourierId())) {
            log.info("Dispatch job {} already declined, returning existing job", jobId);
            return dispatchMapper.toJobResponse(job);
        }

        if (job.getStatus() != DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE) {
            throw new InvalidDispatchStateException("Job is not awaiting courier decision. Current status: " + job.getStatus());
        }

        if (job.getCourierId() == null || !job.getCourierId().equals(courierId)) {
            throw new InvalidDispatchStateException("Courier " + courierId + " is not the assigned courier for job " + jobId);
        }

        Instant now = Instant.now();
        DispatchAssignment currentAssignment = assignmentRepository
                .findFirstByDispatchJobIdAndDecisionOrderByAttemptNumberDesc(jobId, AssignmentDecision.OFFERED)
                .orElse(null);

        if (Boolean.TRUE.equals(request.getAccept())) {
            // Check offer timeout
            if (job.getOfferExpiresAt() != null && job.getOfferExpiresAt().isBefore(now)) {
                job.setStatus(DispatchStatus.EXPIRED);
                if (currentAssignment != null) {
                    currentAssignment.setDecision(AssignmentDecision.EXPIRED);
                    currentAssignment.setRespondedAt(now);
                    currentAssignment.setDecisionReason("Offer acceptance window expired");
                    assignmentRepository.save(currentAssignment);
                }
                jobRepository.save(job);
                throw new InvalidDispatchStateException("Assignment offer has expired");
            }

            job.setStatus(DispatchStatus.ACCEPTED);
            job.setAcceptedAt(now);

            if (currentAssignment != null) {
                currentAssignment.setDecision(AssignmentDecision.ACCEPTED);
                currentAssignment.setRespondedAt(now);
                assignmentRepository.save(currentAssignment);
            }

            DispatchJob saved = jobRepository.saveAndFlush(job);
            syncCarryingCount(courierId);

            outboxEventService.publishEvent(
                    "DispatchJob",
                    saved.getId().toString(),
                    "DispatchJobAcceptedEvent",
                    toJson(Map.of(
                            "eventId", UUID.randomUUID().toString(),
                            "eventType", "COURIER_ACCEPTED",
                            "eventVersion", "1.0",
                            "occurredAt", now.toString(),
                            "jobId", saved.getId(),
                            "parcelId", saved.getParcelId(),
                            "courierId", courierId,
                            "trackingNumber", saved.getTrackingNumber(),
                            "status", "ASSIGNED"
                    ))
            );

            log.info("Courier {} accepted dispatch job {}", courierId, jobId);
            return dispatchMapper.toJobResponse(saved);
        } else {
            // Courier declined
            job.setStatus(DispatchStatus.DECLINED);

            if (currentAssignment != null) {
                currentAssignment.setDecision(AssignmentDecision.DECLINED);
                currentAssignment.setDecisionReason(request.getReason() != null ? request.getReason() : "Declined by courier");
                currentAssignment.setRespondedAt(now);
                assignmentRepository.save(currentAssignment);
            }

            DispatchJob saved = jobRepository.save(job);

            outboxEventService.publishEvent(
                    "DispatchJob",
                    saved.getId().toString(),
                    "DispatchJobDeclinedEvent",
                    toJson(Map.of(
                            "eventId", UUID.randomUUID().toString(),
                            "eventType", "COURIER_DECLINED",
                            "eventVersion", "1.0",
                            "occurredAt", now.toString(),
                            "jobId", saved.getId(),
                            "parcelId", saved.getParcelId(),
                            "courierId", courierId,
                            "trackingNumber", saved.getTrackingNumber(),
                            "status", "DECLINED",
                            "reason", request.getReason() != null ? request.getReason() : ""
                    ))
            );

            log.info("Courier {} declined dispatch job {}: {}", courierId, jobId, request.getReason());
            return dispatchMapper.toJobResponse(saved);
        }
    }

    /**
     * Follows the parcel's lifecycle so a job does not stay ACCEPTED forever. Transitions only move
     * forward, so redelivered or out-of-order events are harmless.
     *
     * @return true when the job changed
     */
    @Transactional
    public boolean applyParcelStatus(String trackingNumber, UUID parcelUuid, String parcelStatus) {
        if (parcelStatus == null) {
            return false;
        }
        Optional<DispatchJob> found = trackingNumber != null && !trackingNumber.isBlank()
                ? jobRepository.findByTrackingNumber(trackingNumber)
                : Optional.empty();
        if (found.isEmpty() && parcelUuid != null) {
            found = jobRepository.findByParcelId(parcelUuid);
        }
        if (found.isEmpty()) {
            log.info("No dispatch job for parcel status event [trackingNumber={}, status={}]", trackingNumber, parcelStatus);
            return false;
        }
        DispatchJob job = jobRepository.findByIdForUpdate(found.get().getId()).orElseThrow();
        DispatchStatus before = job.getStatus();
        Instant now = Instant.now();
        switch (parcelStatus.trim().toLowerCase(Locale.ROOT)) {
            case "picked_up", "in_transit", "out_for_delivery", "failed", "delivery_failed" -> {
                if (before == DispatchStatus.ACCEPTED) {
                    job.setStatus(DispatchStatus.IN_PROGRESS);
                }
            }
            case "delivered" -> {
                if (before == DispatchStatus.ACCEPTED || before == DispatchStatus.IN_PROGRESS) {
                    job.setStatus(DispatchStatus.COMPLETED);
                    job.setCompletedAt(now);
                }
            }
            case "cancelled", "returned" -> {
                if (before != DispatchStatus.COMPLETED && before != DispatchStatus.CANCELLED) {
                    job.setStatus(DispatchStatus.CANCELLED);
                    job.setCancelledAt(now);
                    job.setCancellationReason("Parcel " + parcelStatus.trim().toLowerCase(Locale.ROOT));
                    if (before == DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE) {
                        revokeOpenOffer(job.getId(), job.getCancellationReason(), now);
                    }
                }
            }
            default -> {
                // Other parcel statuses do not change the dispatch job.
            }
        }
        if (job.getStatus() == before) {
            return false;
        }
        jobRepository.saveAndFlush(job);
        if (job.getCourierId() != null) {
            syncCarryingCount(job.getCourierId());
        }
        log.info("Dispatch job {} moved {} -> {} after parcel status {}", job.getId(), before, job.getStatus(), parcelStatus);
        return true;
    }

    @Transactional
    public DispatchJobResponse cancelJob(UUID jobId, String reason, UUID cancelledBy) {
        // Locked like every other transition, so a cancellation cannot interleave with a courier's acceptance.
        DispatchJob job = jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch job not found: " + jobId));

        if (job.getStatus() == DispatchStatus.COMPLETED || job.getStatus() == DispatchStatus.CANCELLED) {
            throw new InvalidDispatchStateException("Cannot cancel job in status: " + job.getStatus());
        }

        Instant now = Instant.now();
        if (job.getStatus() == DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE) {
            revokeOpenOffer(job.getId(), "Job cancelled", now);
        }
        job.setStatus(DispatchStatus.CANCELLED);
        job.setCancelledAt(now);
        job.setCancellationReason(reason != null ? reason : "Cancelled by dispatcher");

        DispatchJob saved = jobRepository.saveAndFlush(job);
        if (saved.getCourierId() != null) {
            syncCarryingCount(saved.getCourierId());
        }

        outboxEventService.publishEvent(
                "DispatchJob",
                saved.getId().toString(),
                "DispatchJobCancelledEvent",
                toJson(cancelledEvent(saved))
        );

        log.info("Cancelled dispatch job {}: {}", jobId, reason);
        return dispatchMapper.toJobResponse(saved);
    }

    @Transactional(readOnly = true)
    public DispatchJobResponse getJobById(UUID jobId) {
        return dispatchMapper.toJobResponse(getJobEntity(jobId));
    }

    @Transactional(readOnly = true)
    public DispatchJobResponse getJobByTrackingNumber(String trackingNumber) {
        DispatchJob job = jobRepository.findByTrackingNumber(trackingNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch job not found with tracking number: " + trackingNumber));
        return dispatchMapper.toJobResponse(job);
    }

    @Transactional(readOnly = true)
    public Page<DispatchJobSummaryResponse> getJobsByStatus(DispatchStatus status, Pageable pageable) {
        if (status != null) {
            return jobRepository.findByStatus(status, pageable).map(dispatchMapper::toJobSummaryResponse);
        }
        return jobRepository.findAll(pageable).map(dispatchMapper::toJobSummaryResponse);
    }

    @Transactional(readOnly = true)
    public Page<DispatchJobSummaryResponse> getUnassignedJobs(String zoneCode, Pageable pageable) {
        return getUnassignedJobs(zoneCode, null, pageable);
    }

    /**
     * The unassigned queue, filtered by zone and by text in the tracking number, pickup city or delivery city across
     * every waiting job (D27), newest first unless the caller asks for another order.
     */
    @Transactional(readOnly = true)
    public Page<DispatchJobSummaryResponse> getUnassignedJobs(String zoneCode, String query, Pageable pageable) {
        String zone = zoneCode == null || zoneCode.isBlank() ? null : zoneCode.trim();
        String text = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String pattern = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        Pageable ordered = pageable.getSort().isSorted() ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                        Sort.by(Sort.Direction.DESC, "createdAt")
                                .and(Sort.by("id")));
        return jobRepository.findUnassignedByZone(
                Arrays.asList(DispatchStatus.PENDING_DISPATCH, DispatchStatus.DECLINED, DispatchStatus.EXPIRED),
                zone,
                pattern,
                ordered
        ).map(dispatchMapper::toJobSummaryResponse);
    }

    @Transactional(readOnly = true)
    public List<DispatchJobSummaryResponse> getActiveAssignments() {
        List<DispatchJobSummaryResponse> summaries = jobRepository.findByStatusIn(ACTIVE_ASSIGNMENTS).stream()
                .map(dispatchMapper::toJobSummaryResponse)
                .collect(Collectors.toList());
        Set<String> courierIds = summaries.stream()
                .map(DispatchJobSummaryResponse::getCourierId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        if (courierIds.isEmpty()) {
            return summaries;
        }
        Map<String, CourierStatusCache> locations = courierCacheRepository.findAllById(courierIds).stream()
                .collect(Collectors.toMap(CourierStatusCache::getCourierId, cache -> cache));
        Instant freshAfter = Instant.now().minus(ProximityMatchingService.LOCATION_FRESHNESS_MINUTES, ChronoUnit.MINUTES);
        for (DispatchJobSummaryResponse summary : summaries) {
            CourierStatusCache cache = locations.get(summary.getCourierId());
            if (cache == null || cache.getCurrentLatitude() == null || cache.getCurrentLongitude() == null) {
                continue;
            }
            Instant updatedAt = cache.getLastLocationUpdatedAt();
            if (updatedAt == null || updatedAt.isBefore(freshAfter)) {
                continue;
            }
            summary.setCourierLatitude(cache.getCurrentLatitude());
            summary.setCourierLongitude(cache.getCurrentLongitude());
        }
        return summaries;
    }

    @Transactional(readOnly = true)
    public List<DispatchJobSummaryResponse> getCourierJobs(String courierId) {
        return jobRepository.findByCourierIdAndStatusIn(
                courierId,
                Arrays.asList(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE, DispatchStatus.ACCEPTED, DispatchStatus.IN_PROGRESS)
        ).stream().map(dispatchMapper::toJobSummaryResponse).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public Map<String, Long> getDashboardSummary() {
        Map<String, Long> summary = new HashMap<>();
        summary.put("pendingDispatch", jobRepository.countByStatus(DispatchStatus.PENDING_DISPATCH));
        summary.put("assignedPendingAcceptance", jobRepository.countByStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE));
        summary.put("accepted", jobRepository.countByStatus(DispatchStatus.ACCEPTED));
        summary.put("inProgress", jobRepository.countByStatus(DispatchStatus.IN_PROGRESS));
        summary.put("completed", jobRepository.countByStatus(DispatchStatus.COMPLETED));
        summary.put("declined", jobRepository.countByStatus(DispatchStatus.DECLINED));
        summary.put("expired", jobRepository.countByStatus(DispatchStatus.EXPIRED));
        return summary;
    }

    public DispatchJob getJobEntity(UUID jobId) {
        return jobRepository.findById(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispatch job not found: " + jobId));
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize dispatch event", e);
        }
    }

    private static Map<String, Object> cancelledEvent(DispatchJob job) {
        Map<String, Object> event = new HashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", "DISPATCH_CANCELLED");
        event.put("eventVersion", "1.0");
        event.put("occurredAt", Instant.now().toString());
        event.put("jobId", job.getId());
        event.put("parcelId", job.getParcelId());
        event.put("trackingNumber", job.getTrackingNumber());
        event.put("status", "CANCELLED");
        event.put("reason", job.getCancellationReason() != null ? job.getCancellationReason() : "");
        return event;
    }
}
