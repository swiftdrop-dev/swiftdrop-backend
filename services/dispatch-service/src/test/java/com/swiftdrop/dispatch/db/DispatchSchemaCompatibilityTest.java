package com.swiftdrop.dispatch.db;

import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.exception.InvalidDispatchStateException;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchAssignmentRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Hibernate validates the persistence mappings against the disposable V1 schema,
 * which is the schema currently in the shared database.
 */
@SpringBootTest
@Transactional
class DispatchSchemaCompatibilityTest {

    private static final String COURIER_ID = "abcdefab-cdef-4abc-8def-abcdefabcdef";

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DispatchPostgres.BASELINE_URL);
        registry.add("spring.datasource.username", DispatchPostgres::username);
        registry.add("spring.datasource.password", DispatchPostgres::password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.target", () -> "1");
        registry.add("swiftdrop.migration.mode", () -> "local");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private CourierStatusCacheRepository cacheRepository;

    @Autowired
    private DispatchJobRepository jobRepository;

    @Autowired
    private DispatchAssignmentRepository assignmentRepository;

    @Test
    void validatesExistingUuidColumnsAndRoundTripsCourierIds() {
        assertThat(text("SELECT version FROM flyway_schema_history WHERE success = true")).isEqualTo("1");
        assertThat(columnType("courier_status_cache", "courier_id")).isEqualTo("uuid");
        assertThat(columnType("dispatch_jobs", "courier_id")).isEqualTo("uuid");
        assertThat(columnType("dispatch_assignments", "courier_id")).isEqualTo("uuid");
        assertThat(count("SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'dispatch_jobs' AND column_name = 'total_fee'"))
                .isZero();

        CourierStatusCache cache = new CourierStatusCache();
        cache.setCourierId(COURIER_ID);
        cache.setCourierName("Existing Courier");
        cache.setCourierPhone("+94770000000");
        cache.setIsOnline(true);
        cache.setIsAvailable(true);
        cache.setCurrentLatitude(new BigDecimal("6.9271000"));
        cache.setCurrentLongitude(new BigDecimal("79.8612000"));
        cacheRepository.saveAndFlush(cache);

        DispatchJob job = new DispatchJob();
        job.setParcelId(UUID.randomUUID());
        job.setTrackingNumber("SWF-UUID-" + UUID.randomUUID());
        job.setMerchantId(UUID.randomUUID());
        job.setCourierId(COURIER_ID.toUpperCase());
        job.setPickupStreetAddress("1 Pickup Street");
        job.setPickupCity("Colombo");
        job.setPickupLatitude(new BigDecimal("6.9271000"));
        job.setPickupLongitude(new BigDecimal("79.8612000"));
        job.setDeliveryStreetAddress("2 Delivery Street");
        job.setDeliveryCity("Kandy");
        job.setDeliveryLatitude(new BigDecimal("7.2906000"));
        job.setDeliveryLongitude(new BigDecimal("80.6337000"));
        job.setParcelWeightKg(new BigDecimal("1.50"));
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setCourierId(COURIER_ID);
        assignment.setAttemptNumber(1);
        assignment.setDecision(AssignmentDecision.OFFERED);
        job.addAssignment(assignment);
        DispatchJob saved = jobRepository.saveAndFlush(job);
        entityManager.clear();

        CourierStatusCache loadedCache = cacheRepository.findById(COURIER_ID).orElseThrow();
        assertThat(loadedCache.getCourierId()).isEqualTo(COURIER_ID);
        assertThat(loadedCache.getCourierName()).isEqualTo("Existing Courier");
        assertThat(cacheRepository.findByCourierIdForUpdate(COURIER_ID.toUpperCase())).isPresent();

        loadedCache.setIsAvailable(false);
        loadedCache.setCourierName("Updated Courier");
        cacheRepository.saveAndFlush(loadedCache);
        entityManager.clear();

        CourierStatusCache updated = cacheRepository.findById(COURIER_ID).orElseThrow();
        assertThat(updated.getIsAvailable()).isFalse();
        assertThat(updated.getCourierName()).isEqualTo("Updated Courier");
        assertThat(updated.getCourierId()).isEqualTo(COURIER_ID);

        DispatchJob loadedJob = jobRepository.findById(saved.getId()).orElseThrow();
        assertThat(loadedJob.getCourierId()).isEqualTo(COURIER_ID);
        assertThat(loadedJob.getAssignments()).singleElement()
                .extracting(DispatchAssignment::getCourierId)
                .isEqualTo(COURIER_ID);
        assertThat(jobRepository.findByCourierIdAndStatusIn(COURIER_ID, List.of(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE)))
                .extracting(DispatchJob::getId)
                .contains(saved.getId());
        assertThat(assignmentRepository.findByCourierIdOrderByOfferedAtDesc(COURIER_ID))
                .singleElement()
                .extracting(DispatchAssignment::getCourierId)
                .isEqualTo(COURIER_ID);
        assertThat(text("SELECT courier_id::text FROM courier_status_cache WHERE courier_name = 'Updated Courier'"))
                .isEqualTo(COURIER_ID);
        assertThat(text("SELECT pg_typeof(courier_id)::text FROM dispatch_jobs WHERE id = '" + saved.getId() + "'"))
                .isEqualTo("uuid");
    }

    @Test
    void rejectsANonUuidCourierIdBeforeWriting() {
        CourierStatusCache cache = new CourierStatusCache();
        cache.setCourierId("cou_001");
        cache.setCourierName("Directory Courier");
        cache.setCourierPhone("+94770000000");

        assertThatThrownBy(() -> cacheRepository.saveAndFlush(cache))
                .satisfies(DispatchSchemaCompatibilityTest::hasInvalidCourierId);
    }

    private String columnType(String table, String column) {
        return text("""
                SELECT udt_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = '%s' AND column_name = '%s'
                """.formatted(table, column));
    }

    private int count(String sql) {
        return ((Number) entityManager.createNativeQuery(sql).getSingleResult()).intValue();
    }

    private String text(String sql) {
        Object value = entityManager.createNativeQuery(sql).getSingleResult();
        return value == null ? null : value.toString();
    }

    private static void hasInvalidCourierId(Throwable thrown) {
        Throwable current = thrown;
        while (current != null) {
            if (current instanceof InvalidDispatchStateException invalid &&
                    "Courier id must be a UUID".equals(invalid.getMessage())) {
                return;
            }
            current = current.getCause();
        }
        throw new AssertionError("Expected a UUID courier id rejection", thrown);
    }
}
