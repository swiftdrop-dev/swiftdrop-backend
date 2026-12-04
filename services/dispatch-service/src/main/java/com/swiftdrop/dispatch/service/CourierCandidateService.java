package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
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
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Ranks couriers a dispatcher can offer a job to.
 *
 * <p>The courier directory is the source of truth for who exists and who is on duty. The local
 * {@code courier_status_cache} only adds a location when one was reported in the last 15 minutes;
 * no component currently reports courier locations, so most candidates carry no distance.
 * Candidates with a known distance are ranked first by distance and load; the rest follow by
 * load and rating.
 */
@Service
public class CourierCandidateService {

    private final CourierDirectoryClient courierDirectoryClient;
    private final DispatchJobRepository jobRepository;
    private final CourierStatusCacheRepository cacheRepository;
    private final ProximityMatchingService proximityMatchingService;

    public CourierCandidateService(CourierDirectoryClient courierDirectoryClient,
                                   DispatchJobRepository jobRepository,
                                   CourierStatusCacheRepository cacheRepository,
                                   ProximityMatchingService proximityMatchingService) {
        this.courierDirectoryClient = courierDirectoryClient;
        this.jobRepository = jobRepository;
        this.cacheRepository = cacheRepository;
        this.proximityMatchingService = proximityMatchingService;
    }

    @Transactional(readOnly = true)
    public List<CourierCandidateResponse> findCandidates(DispatchJob job, BigDecimal maxRadiusKm) {
        double radiusKm = proximityMatchingService.resolveRadiusKm(maxRadiusKm);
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

            BigDecimal distance = distanceKm(job, cached);
            if (distance != null && distance.doubleValue() > radiusKm) {
                continue;
            }
            Double score = distance == null ? null : distance.doubleValue() * 0.6 + activeLoad * 2.0;
            ranked.add(new Ranked(new CourierCandidateResponse(
                    courierId,
                    courier.name(),
                    courier.phone(),
                    courier.vehicleType(),
                    distance,
                    activeLoad,
                    capacity,
                    score), courier.rating()));
        }

        ranked.sort(Comparator
                .comparing((Ranked r) -> r.candidate().getMatchScore() == null)
                .thenComparing(r -> r.candidate().getMatchScore(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(r -> r.candidate().getActiveDeliveriesCount())
                .thenComparing(Ranked::rating, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(r -> r.candidate().getCourierName(), Comparator.nullsLast(Comparator.naturalOrder())));
        return ranked.stream().map(Ranked::candidate).toList();
    }

    private BigDecimal distanceKm(DispatchJob job, CourierStatusCache cached) {
        if (cached == null || cached.getCurrentLatitude() == null || cached.getCurrentLongitude() == null
                || cached.getLastLocationUpdatedAt() == null || proximityMatchingService.isStaleLocation(cached)
                || job.getPickupLatitude() == null || job.getPickupLongitude() == null) {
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
