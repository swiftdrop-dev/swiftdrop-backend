package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.entity.enums.VehicleType;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CourierCandidateServiceTest {

    private static final String NEAR = "11111111-1111-4111-8111-111111111111";
    private static final String UNLOCATED_IDLE = "22222222-2222-4222-8222-222222222222";
    private static final String UNLOCATED_BUSY = "33333333-3333-4333-8333-333333333333";
    private static final String PENDING = "44444444-4444-4444-8444-444444444444";
    private static final String FULL = "55555555-5555-4555-8555-555555555555";

    @Mock
    private CourierDirectoryClient directory;
    @Mock
    private DispatchJobRepository jobRepository;
    @Mock
    private CourierStatusCacheRepository cacheRepository;

    private CourierCandidateService service;
    private DispatchJob job;

    @BeforeEach
    void setUp() {
        service = new CourierCandidateService(directory, jobRepository, cacheRepository, new ProximityMatchingService(cacheRepository));
        job = new DispatchJob();
        job.setId(UUID.randomUUID());
        job.setPickupLatitude(new BigDecimal("6.9271000"));
        job.setPickupLongitude(new BigDecimal("79.8612000"));
        job.setRequiredVehicleType(VehicleType.MOTORCYCLE);
    }

    @Test
    void ranksLocatedCouriersFirstAndSkipsBusyOrIneligibleOnes() {
        when(directory.listCouriers()).thenReturn(List.of(
                courier(UNLOCATED_BUSY, "MOTORCYCLE", 4.99),
                courier(UNLOCATED_IDLE, "THREE_WHEEL", 4.10),
                courier(NEAR, "MOTORCYCLE", 4.50),
                courier(PENDING, "MOTORCYCLE", 5.0),
                courier(FULL, "VAN", 5.0),
                new CourierSnapshot("cou_x", true, null, "Unlinked", null, "MOTORCYCLE", 5.0),
                new CourierSnapshot("cou_y", false, "66666666-6666-4666-8666-666666666666", "Off duty", null, "MOTORCYCLE", 5.0)));
        List<DispatchJob> active = new ArrayList<>();
        active.add(job(UNLOCATED_BUSY, DispatchStatus.IN_PROGRESS));
        active.add(job(PENDING, DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE));
        for (int i = 0; i < 4; i++) {
            active.add(job(FULL, DispatchStatus.ACCEPTED));
        }
        when(jobRepository.findByStatusIn(any())).thenReturn(active);
        CourierStatusCache located = new CourierStatusCache();
        located.setCourierId(NEAR);
        located.setCurrentLatitude(new BigDecimal("6.9300000"));
        located.setCurrentLongitude(new BigDecimal("79.8600000"));
        located.setLastLocationUpdatedAt(Instant.now().minus(2, ChronoUnit.MINUTES));
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of(located));

        List<CourierCandidateResponse> candidates = service.findCandidates(job, null);

        assertThat(candidates).extracting(CourierCandidateResponse::getCourierId)
                .containsExactly(NEAR, UNLOCATED_IDLE, UNLOCATED_BUSY);
        assertThat(candidates.get(0).getDistanceKm()).isNotNull();
        assertThat(candidates.get(1).getDistanceKm()).isNull();
        assertThat(candidates.get(1).getVehicleType()).isEqualTo("THREE_WHEEL");
        assertThat(candidates.get(2).getActiveDeliveriesCount()).isEqualTo(1);
        assertThat(candidates.get(2).getMaxCapacity()).isEqualTo(4);
    }

    @Test
    void excludesCouriersAlreadyOfferedThisJobAndTooSmallVehicles() {
        DispatchAssignment declined = new DispatchAssignment();
        declined.setCourierId(NEAR);
        job.addAssignment(declined);
        job.setRequiredVehicleType(VehicleType.VAN);
        when(directory.listCouriers()).thenReturn(List.of(
                courier(NEAR, "VAN", 5.0),
                courier(UNLOCATED_IDLE, "MOTORCYCLE", 5.0),
                courier(UNLOCATED_BUSY, "VAN", 4.0)));
        when(jobRepository.findByStatusIn(any())).thenReturn(List.of());
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of());

        assertThat(service.findCandidates(job, null)).extracting(CourierCandidateResponse::getCourierId)
                .containsExactly(UNLOCATED_BUSY);
    }

    private static CourierSnapshot courier(String userId, String vehicle, double rating) {
        return new CourierSnapshot("cou_" + userId.charAt(0), true, userId, "Courier " + userId.charAt(0),
                "+94770000000", vehicle, rating);
    }

    private static DispatchJob job(String courierId, DispatchStatus status) {
        DispatchJob other = new DispatchJob();
        other.setId(UUID.randomUUID());
        other.setCourierId(courierId);
        other.setStatus(status);
        return other;
    }
}
