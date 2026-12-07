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
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import com.swiftdrop.dispatch.entity.DispatchZone;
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
    @Mock
    private DispatchZoneRepository zoneRepository;

    private CourierCandidateService service;
    private DispatchJob job;

    @BeforeEach
    void setUp() {
        service = new CourierCandidateService(directory, jobRepository, cacheRepository, new ProximityMatchingService(cacheRepository), zoneRepository);
        job = new DispatchJob();
        job.setId(UUID.randomUUID());
        job.setPickupLatitude(new BigDecimal("6.9271000"));
        job.setPickupLongitude(new BigDecimal("79.8612000"));
        job.setRequiredVehicleType(VehicleType.MOTORCYCLE);
    }

    @Test
    void withAPickupPinOnlyLocatedCouriersWithinTheRadiusAreListedNearestFirst() {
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

        // D13: couriers without a location cannot be placed within the radius, so they are not offered.
        assertThat(candidates).extracting(CourierCandidateResponse::getCourierId).containsExactly(NEAR);
        assertThat(candidates.get(0).getDistanceKm()).isNotNull();
        assertThat(candidates.get(0).getLocationNote()).isNull();
    }

    @Test
    void candidateListsCarryNoPhoneNumbers_D42() throws Exception {
        when(directory.listCouriers()).thenReturn(List.of(
                new CourierSnapshot("cou_near", true, NEAR, "Near Courier", "+94771234567", "MOTORCYCLE", 4.5)));
        when(jobRepository.findByStatusIn(any())).thenReturn(new ArrayList<>());
        CourierStatusCache located = new CourierStatusCache();
        located.setCourierId(NEAR);
        located.setCourierPhone("+94771234567");
        located.setCurrentLatitude(new BigDecimal("6.9300000"));
        located.setCurrentLongitude(new BigDecimal("79.8600000"));
        located.setLastLocationUpdatedAt(Instant.now().minus(2, ChronoUnit.MINUTES));
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of(located));

        List<CourierCandidateResponse> candidates = service.findCandidates(job, null);

        assertThat(candidates).extracting(CourierCandidateResponse::getCourierId).containsExactly(NEAR);
        assertThat(candidates.get(0).getCourierPhone()).isNull();
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(candidates))
                .doesNotContain("courierPhone").doesNotContain("+9477");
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
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of(
                at(NEAR, "6.93", "79.86"), at(UNLOCATED_IDLE, "6.93", "79.86"), at(UNLOCATED_BUSY, "6.93", "79.86")));

        assertThat(service.findCandidates(job, null)).extracting(CourierCandidateResponse::getCourierId)
                .containsExactly(UNLOCATED_BUSY);
    }

    @Test
    void rankingFollowsDistanceAndTheRadiusIsApplied() {
        when(directory.listCouriers()).thenReturn(List.of(courier(NEAR, "MOTORCYCLE", 4.0),
                courier(UNLOCATED_IDLE, "MOTORCYCLE", 5.0), courier(UNLOCATED_BUSY, "MOTORCYCLE", 5.0)));
        when(jobRepository.findByStatusIn(any())).thenReturn(List.of());
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of(
                at(NEAR, "6.9300", "79.8600"),            // ~0.4 km
                at(UNLOCATED_IDLE, "7.0900", "79.9900"),   // ~23 km (Gampaha side)
                at(UNLOCATED_BUSY, "9.6615", "80.0255"))); // Jaffna, ~300 km

        List<CourierCandidateResponse> candidates = service.findCandidates(job, null);
        assertThat(candidates).extracting(CourierCandidateResponse::getCourierId).containsExactly(NEAR, UNLOCATED_IDLE);
        assertThat(candidates.get(1).getDistanceKm().doubleValue()).isBetween(15.0, 30.0);
        assertThat(service.findCandidates(job, new BigDecimal("10"))).extracting(CourierCandidateResponse::getCourierId)
                .containsExactly(NEAR);
    }

    @Test
    void withoutAPinOnlyCouriersInsideTheJobsZoneAreListedLabelledAndWithoutADistance() {
        job.setPickupLatitude(null);
        job.setPickupLongitude(null);
        job.setZoneCode("ZONE_WP_COLOMBO");
        when(zoneRepository.findByZoneCode("ZONE_WP_COLOMBO")).thenReturn(java.util.Optional.of(colombo()));
        when(directory.listCouriers()).thenReturn(List.of(courier(NEAR, "MOTORCYCLE", 4.0),
                courier(UNLOCATED_IDLE, "MOTORCYCLE", 5.0), courier(UNLOCATED_BUSY, "MOTORCYCLE", 5.0)));
        when(jobRepository.findByStatusIn(any())).thenReturn(List.of());
        when(cacheRepository.findAllById(anyIterable())).thenReturn(List.of(
                at(NEAR, "6.9300", "79.8600"),             // inside the 10 km zone
                at(UNLOCATED_IDLE, "7.0900", "79.9900"))); // 23 km out; UNLOCATED_BUSY has no location

        List<CourierCandidateResponse> candidates = service.findCandidates(job, null);
        assertThat(candidates).extracting(CourierCandidateResponse::getCourierId).containsExactly(NEAR);
        assertThat(candidates.get(0).getDistanceKm()).as("never measured from the zone centre").isNull();
        assertThat(candidates.get(0).getLocationNote()).isEqualTo("pickup location unknown: courier is inside zone ZONE_WP_COLOMBO");
        assertThat(service.describeBasis(job, null)).startsWith("Pickup location unknown: couriers currently inside dispatch zone ZONE_WP_COLOMBO");
    }

    @Test
    void withoutAPinOrAZoneNobodyIsMatchedAndTheDispatcherIsToldWhy() {
        job.setPickupLatitude(null);
        job.setPickupLongitude(null);
        job.setZoneCode("ZONE_NOWHERE");
        when(zoneRepository.findByZoneCode("ZONE_NOWHERE")).thenReturn(java.util.Optional.empty());

        assertThat(service.findCandidates(job, null)).isEmpty();
        assertThat(service.describeBasis(job, null)).isEqualTo("Pickup location unknown and no dispatch zone is configured for "
                + "ZONE_NOWHERE: no courier can be matched; ask the sender for the pickup location");
        org.mockito.Mockito.verifyNoInteractions(directory);
    }

    private static DispatchZone colombo() {
        DispatchZone zone = new DispatchZone();
        zone.setZoneCode("ZONE_WP_COLOMBO");
        zone.setCenterLatitude(new BigDecimal("6.9271"));
        zone.setCenterLongitude(new BigDecimal("79.8612"));
        zone.setRadiusKm(new BigDecimal("10.00"));
        zone.setIsActive(true);
        return zone;
    }

    private static CourierStatusCache at(String courierId, String lat, String lng) {
        CourierStatusCache c = new CourierStatusCache();
        c.setCourierId(courierId);
        c.setCurrentLatitude(new BigDecimal(lat));
        c.setCurrentLongitude(new BigDecimal(lng));
        c.setLastLocationUpdatedAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        return c;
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
