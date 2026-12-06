package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.dto.response.CourierCandidateResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.DispatchZone;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The zones migration V5 seeds (D13): one per pricing zone, each covering every district its pricing zone prices, so a
 * fresh database matches an unpinned booking from any of the 25 districts to a courier standing in that district.
 */
class SeededDispatchZonesTest {

    /** District capital and pricing zone, as merchant-service ServiceZones and the booking form map them. */
    private static final Map<String, Object[]> DISTRICTS = new LinkedHashMap<>();

    static {
        put("Colombo", 6.9271, 79.8612, "ZONE_WP_COLOMBO");
        put("Gampaha", 7.0873, 79.9990, "ZONE_WP_SUBURB");
        put("Kalutara", 6.5854, 79.9607, "ZONE_WP_SUBURB");
        for (Object[] d : new Object[][]{
                {"Kandy", 7.2906, 80.6337}, {"Matale", 7.4675, 80.6234}, {"Nuwara Eliya", 6.9497, 80.7891},
                {"Kurunegala", 7.4863, 80.3647}, {"Kegalle", 7.2513, 80.3464}, {"Anuradhapura", 8.3114, 80.4037},
                {"Polonnaruwa", 7.9403, 81.0188}, {"Badulla", 6.9934, 81.0550}, {"Monaragala", 6.8728, 81.3507},
                {"Jaffna", 9.6615, 80.0255}, {"Kilinochchi", 9.3803, 80.3770}, {"Mannar", 8.9810, 79.9044},
                {"Vavuniya", 8.7514, 80.4971}, {"Mullaitivu", 9.2671, 80.8142}, {"Batticaloa", 7.7310, 81.6747},
                {"Ampara", 7.2910, 81.6724}, {"Trincomalee", 8.5874, 81.2152}, {"Puttalam", 8.0362, 79.8283}}) {
            put((String) d[0], (double) d[1], (double) d[2], "ZONE_CP_KANDY");
        }
        put("Galle", 6.0535, 80.2210, "ZONE_SP_GALLE");
        put("Matara", 5.9549, 80.5550, "ZONE_SP_GALLE");
        put("Hambantota", 6.1241, 81.1185, "ZONE_SP_GALLE");
        put("Ratnapura", 6.6828, 80.3992, "ZONE_SP_GALLE");
    }

    private static void put(String name, double lat, double lng, String zone) {
        DISTRICTS.put(name, new Object[]{lat, lng, zone});
    }

    /** Rows of the migration, read from the SQL file Flyway runs. */
    static Map<String, DispatchZone> seededZones() throws IOException {
        String sql;
        try (InputStream in = SeededDispatchZonesTest.class.getResourceAsStream("/db/migration/V5__seed_dispatch_zones.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher m = Pattern.compile("\\('(ZONE_[A-Z_]+)',.*?([0-9.]+),\\s*([0-9.]+),\\s*([0-9.]+),\\s*TRUE\\)", Pattern.DOTALL).matcher(sql);
        Map<String, DispatchZone> zones = new LinkedHashMap<>();
        while (m.find()) {
            DispatchZone z = new DispatchZone();
            z.setZoneCode(m.group(1));
            z.setCenterLatitude(new BigDecimal(m.group(2)));
            z.setCenterLongitude(new BigDecimal(m.group(3)));
            z.setRadiusKm(new BigDecimal(m.group(4)));
            z.setIsActive(true);
            zones.put(z.getZoneCode(), z);
        }
        return zones;
    }

    @Test
    void oneZonePerPricingZoneAndNothingElse() throws IOException {
        assertThat(seededZones().keySet())
                .containsExactlyInAnyOrder("ZONE_WP_COLOMBO", "ZONE_WP_SUBURB", "ZONE_CP_KANDY", "ZONE_SP_GALLE");
        assertThat(seededZones().values()).allSatisfy(z -> {
            assertThat(z.getCenterLatitude().doubleValue()).isBetween(5.8, 10.0);
            assertThat(z.getCenterLongitude().doubleValue()).isBetween(79.4, 82.0);
        });
    }

    @Test
    void everyDistrictCapitalLiesWellInsideItsZoneWithRoomForTheDistrictsExtent() throws IOException {
        ProximityMatchingService geo = new ProximityMatchingService(mock(CourierStatusCacheRepository.class));
        Map<String, DispatchZone> zones = seededZones();
        DISTRICTS.forEach((name, d) -> {
            DispatchZone z = zones.get((String) d[2]);
            double km = geo.calculateHaversineDistanceKm(z.getCenterLatitude().doubleValue(), z.getCenterLongitude().doubleValue(),
                    (double) d[0], (double) d[1]);
            assertThat(km + 25).as("%s in %s", name, z.getZoneCode()).isLessThanOrEqualTo(z.getRadiusKm().doubleValue());
        });
    }

    @Test
    void anUnpinnedBookingFromAnyDistrictFindsACourierStandingInThatDistrict() throws IOException {
        Map<String, DispatchZone> zones = seededZones();
        CourierDirectoryClient directory = mock(CourierDirectoryClient.class);
        DispatchJobRepository jobs = mock(DispatchJobRepository.class);
        CourierStatusCacheRepository cache = mock(CourierStatusCacheRepository.class);
        DispatchZoneRepository zoneRepository = mock(DispatchZoneRepository.class);
        when(zoneRepository.findByZoneCode(anyString())).thenAnswer(i -> Optional.ofNullable(zones.get(i.<String>getArgument(0))));
        when(jobs.findByStatusIn(any())).thenReturn(List.of());
        CourierCandidateService service = new CourierCandidateService(directory, jobs, cache,
                new ProximityMatchingService(cache), zoneRepository);

        DISTRICTS.forEach((name, d) -> {
            String courierId = UUID.randomUUID().toString();
            when(directory.listCouriers()).thenReturn(List.of(
                    new CourierSnapshot("cou_1", true, courierId, "Courier in " + name, "+94770000001", "MOTORCYCLE", 4.5)));
            CourierStatusCache located = new CourierStatusCache();
            located.setCourierId(courierId);
            located.setCurrentLatitude(BigDecimal.valueOf((double) d[0]));
            located.setCurrentLongitude(BigDecimal.valueOf((double) d[1]));
            located.setLastLocationUpdatedAt(Instant.now());
            when(cache.findAllById(anyIterable())).thenReturn(List.of(located));

            DispatchJob job = new DispatchJob();
            job.setId(UUID.randomUUID());
            job.setZoneCode((String) d[2]);

            List<CourierCandidateResponse> found = service.findCandidates(job, null);
            assertThat(found).as(name).extracting(CourierCandidateResponse::getCourierId).containsExactly(courierId);
            assertThat(found.get(0).getLocationNote()).isEqualTo("pickup location unknown: courier is inside zone " + d[2]);
            assertThat(service.describeBasis(job, null)).as(name).contains("inside dispatch zone " + d[2]);
        });
    }
}
