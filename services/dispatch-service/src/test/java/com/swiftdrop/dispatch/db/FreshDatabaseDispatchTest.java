package com.swiftdrop.dispatch.db;

import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.DispatchZone;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import com.swiftdrop.dispatch.service.CourierCandidateService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * D13: dispatch-service started on an empty database runs its migrations, which seed one dispatch zone per pricing
 * zone, and then matches a booking without a map pin to the couriers inside its zone with no manual step.
 */
@SpringBootTest
@Transactional
class FreshDatabaseDispatchTest {

    @DynamicPropertySource
    static void emptyDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DispatchPostgres.FRESH_URL);
        registry.add("spring.datasource.username", DispatchPostgres::username);
        registry.add("spring.datasource.password", DispatchPostgres::password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("swiftdrop.migration.mode", () -> "local");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @MockitoBean
    private CourierDirectoryClient directory;

    @Autowired private DispatchZoneRepository zones;
    @Autowired private DispatchJobRepository jobs;
    @Autowired private CourierStatusCacheRepository cache;
    @Autowired private CourierCandidateService candidates;

    @Test
    void theFourPricingZonesExistWithoutAnyManualStep() {
        assertThat(zones.findAll()).extracting(DispatchZone::getZoneCode)
                .containsExactlyInAnyOrder("ZONE_WP_COLOMBO", "ZONE_WP_SUBURB", "ZONE_CP_KANDY", "ZONE_SP_GALLE");
        assertThat(zones.findAll()).allSatisfy(z -> {
            assertThat(z.getIsActive()).isTrue();
            assertThat(z.getRadiusKm()).isPositive();
        });
    }

    @Test
    void anUnpinnedJaffnaBookingIsMatchedToACourierInJaffna() {
        String courierId = UUID.randomUUID().toString();
        CourierStatusCache located = new CourierStatusCache();
        located.setCourierId(courierId);
        located.setCurrentLatitude(new BigDecimal("9.6615000"));
        located.setCurrentLongitude(new BigDecimal("80.0255000"));
        located.setLastLocationUpdatedAt(Instant.now());
        located.setIsOnline(true);
        located.setIsAvailable(true);
        cache.saveAndFlush(located);
        when(directory.listCouriers()).thenReturn(List.of(
                new CourierSnapshot("cou_jaffna", true, courierId, "Jaffna Courier", "+94770000002", "MOTORCYCLE", 4.8)));

        DispatchJob job = new DispatchJob();
        job.setParcelId(UUID.randomUUID());
        job.setTrackingNumber("SWF-FRESH-1");
        job.setMerchantId(UUID.randomUUID());
        job.setZoneCode("ZONE_CP_KANDY"); // Jaffna is priced in this zone
        job.setPickupStreetAddress("1 Hospital Road");
        job.setPickupCity("Jaffna");
        job.setDeliveryStreetAddress("2 Main Street");
        job.setDeliveryCity("Kandy");
        job.setParcelWeightKg(new BigDecimal("1.00"));
        job.setStatus(DispatchStatus.PENDING_DISPATCH);
        job = jobs.saveAndFlush(job);

        assertThat(candidates.describeBasis(job, null)).contains("inside dispatch zone ZONE_CP_KANDY");
        List<CourierCandidateResponse> found = candidates.findCandidates(job, null);
        assertThat(found).extracting(CourierCandidateResponse::getCourierId).containsExactly(courierId);
        assertThat(found.get(0).getDistanceKm()).isNull();
    }
}
