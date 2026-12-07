package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.DispatchZone;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Ranks couriers a dispatcher can offer a job to.
 *
 * <p>The courier directory is the source of truth for who exists and who is on duty. The local
 * {@code courier_status_cache} adds a location when one was reported in the last 15 minutes.
 *
 * <p>D13: with a pickup pin, only couriers with a fresh location within the radius (at most
 * {@link ProximityMatchingService#MAX_DISPATCH_RADIUS_KM} km) are listed, nearest and least loaded first. Without a
 * pin, only couriers whose current location is inside the job's dispatch zone are listed, without a distance and
 * labelled "pickup location unknown". The address text is never geocoded and the zone centre is never used as
 * the pickup point.
 */
@Service
public class CourierCandidateService {

    private final CourierDirectoryClient courierDirectoryClient;
    private final DispatchJobRepository jobRepository;
    private final CourierStatusCacheRepository cacheRepository;
    private final ProximityMatchingService proximityMatchingService;
    private final DispatchZoneRepository zoneRepository;

    public CourierCandidateService(CourierDirectoryClient courierDirectoryClient,
                                   DispatchJobRepository jobRepository,
                                   CourierStatusCacheRepository cacheRepository,
                                   ProximityMatchingService proximityMatchingService,
                                   DispatchZoneRepository zoneRepository) {
        this.courierDirectoryClient = courierDirectoryClient;
        this.jobRepository = jobRepository;
        this.cacheRepository = cacheRepository;
        this.proximityMatchingService = proximityMatchingService;
        this.zoneRepository = zoneRepository;
    }

    static boolean hasPickupPin(DispatchJob job) {
        return job.getPickupLatitude() != null && job.getPickupLongitude() != null;
    }

    /** The active dispatch zone the job is filed under, if one is configured. */
    @Transactional(readOnly = true)
    public Optional<DispatchZone> zoneOf(DispatchJob job) {
        DispatchZone zone = job.getZone();
        if (zone == null && job.getZoneCode() != null) {
            zone = zoneRepository.findByZoneCode(job.getZoneCode()).orElse(null);
        }
        return Optional.ofNullable(zone)
                .filter(z -> !Boolean.FALSE.equals(z.getIsActive()))
                .filter(z -> z.getCenterLatitude() != null && z.getCenterLongitude() != null && z.getRadiusKm() != null);
    }

    /** What the candidate list is based on, for the dispatcher. */
    @Transactional(readOnly = true)
    public String describeBasis(DispatchJob job, BigDecimal maxRadiusKm) {
        if (hasPickupPin(job)) {
            return "Couriers within " + BigDecimal.valueOf(proximityMatchingService.resolveRadiusKm(maxRadiusKm)).stripTrailingZeros().toPlainString()
                    + " km of the pickup pin, nearest first";
        }
        return zoneOf(job)
                .map(z -> "Pickup location unknown: couriers currently inside dispatch zone " + z.getZoneCode()
                        + "; distance to the pickup cannot be computed")
                .orElse("Pickup location unknown and no dispatch zone is configured for "
                        + (job.getZoneCode() == null ? "this job" : job.getZoneCode())
                        + ": no courier can be matched; ask the sender for the pickup location");
    }

    @Transactional(readOnly = true)
    public List<CourierCandidateResponse> findCandidates(DispatchJob job, BigDecimal maxRadiusKm) {
        double radiusKm = proximityMatchingService.resolveRadiusKm(maxRadiusKm);
        boolean pinned = hasPickupPin(job);
        DispatchZone zone = pinned ? null : zoneOf(job).orElse(null);
        if (!pinned && zone == null) {
            return List.of();
        }
        Set<String> alreadyOffered = new HashSet<>();
        for (DispatchAssignment assignment : job.getAssignments()) {
            alreadyOffered.add(assignment.getCourierId());
        }

        List<CourierSnapshot> directory = courierDirectoryClient.listCouriers().stream()
                .filter(CourierSnapshot::isLinkedToUser)
                .filter(courier -> Boolean.TRUE.equals(courier.available()))
                .filter(courier -> !alreadyOffered.contains(courier.userId()))
                .toList();
        if (directory.isEmpty()) {
            return List.of();
        }

        Map<String, Long> load = new HashMap<>();
        Set<String> pendingOffer = new HashSet<>();
        for (DispatchJob active : jobRepository.findByStatusIn(DispatchJobService.ACTIVE_ASSIGNMENTS)) {
            if (active.getCourierId() == null || active.getId().equals(job.getId())) {
                continue;
            }
            if (active.getStatus() == DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE) {
                pendingOffer.add(active.getCourierId());
            } else {
                load.merge(active.getCourierId(), 1L, Long::sum);
            }
        }
        Map<String, CourierStatusCache> cache = cacheRepository
                .findAllById(directory.stream().map(CourierSnapshot::userId).toList()).stream()
                .collect(Collectors.toMap(CourierStatusCache::getCourierId, Function.identity()));

        List<Ranked> ranked = new ArrayList<>();
        for (CourierSnapshot courier : directory) {
            String courierId = courier.userId();
            if (pendingOffer.contains(courierId)) {
                continue;
            }
            CourierStatusCache cached = cache.get(courierId);
            int capacity = cached != null && cached.getMaxCapacity() != null
                    ? cached.getMaxCapacity() : DispatchJobService.DEFAULT_MAX_CAPACITY;
            int activeLoad = load.getOrDefault(courierId, 0L).intValue();
            if (activeLoad >= capacity) {
                continue;
            }
            if (!proximityMatchingService.isVehicleCompatible(
                    ProximityMatchingService.capabilityOf(courier.vehicleType()), job.getRequiredVehicleType())) {
                continue;
            }

            BigDecimal distance = null;
            Double score = null;
            String note = null;
            if (pinned) {
                distance = distanceKm(job, cached);
                if (distance == null || distance.doubleValue() > radiusKm) {
                    continue;
                }
                score = distance.doubleValue() * 0.6 + activeLoad * 2.0;
            } else {
                if (!insideZone(zone, cached)) {
                    continue;
                }
                note = "pickup location unknown: courier is inside zone " + zone.getZoneCode();
            }
            CourierCandidateResponse candidate = new CourierCandidateResponse(
                    courierId,
                    courier.name(),
                    null, // D42: no phone numbers in candidate lists (need-to-know)
                    courier.vehicleType(),
                    distance,
                    activeLoad,
                    capacity,
                    score);
            candidate.setLocationNote(note);
            ranked.add(new Ranked(candidate, courier.rating()));
        }

        ranked.sort(Comparator
                .comparing((Ranked r) -> r.candidate().getMatchScore() == null)
                .thenComparing(r -> r.candidate().getMatchScore(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(r -> r.candidate().getActiveDeliveriesCount())
                .thenComparing(Ranked::rating, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(r -> r.candidate().getCourierName(), Comparator.nullsLast(Comparator.naturalOrder())));
        return ranked.stream().map(Ranked::candidate).toList();
    }

    private boolean hasFreshLocation(CourierStatusCache cached) {
        return cached != null && cached.getCurrentLatitude() != null && cached.getCurrentLongitude() != null
                && cached.getLastLocationUpdatedAt() != null && !proximityMatchingService.isStaleLocation(cached);
    }

    /** The courier's real current location is within the zone's radius of its centre. */
    private boolean insideZone(DispatchZone zone, CourierStatusCache cached) {
        if (!hasFreshLocation(cached)) {
            return false;
        }
        double km = proximityMatchingService.calculateHaversineDistanceKm(
                zone.getCenterLatitude().doubleValue(), zone.getCenterLongitude().doubleValue(),
                cached.getCurrentLatitude().doubleValue(), cached.getCurrentLongitude().doubleValue());
        return km <= zone.getRadiusKm().doubleValue();
    }

    private BigDecimal distanceKm(DispatchJob job, CourierStatusCache cached) {
        if (!hasFreshLocation(cached) || !hasPickupPin(job)) {
            return null;
        }
        double km = proximityMatchingService.calculateHaversineDistanceKm(
                job.getPickupLatitude().doubleValue(), job.getPickupLongitude().doubleValue(),
                cached.getCurrentLatitude().doubleValue(), cached.getCurrentLongitude().doubleValue());
        return BigDecimal.valueOf(km).setScale(2, RoundingMode.HALF_UP);
    }

    private record Ranked(CourierCandidateResponse candidate, Double rating) {
    }
}
