package com.swiftdrop.dispatch.db;

import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchAssignment;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.AssignmentDecision;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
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

/**
 * Hibernate validates the persistence mappings against a disposable database migrated to the latest version (V5).
 * The shared dispatcherdb has had V2 applied (flyway_schema_history: version 2, success), so its
 * courier_id columns are varchar(64) and dispatch_jobs.total_fee exists.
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
    void validatesTheSharedSchemaAndRoundTripsCourierIdsAndFee() {
        assertThat(text("SELECT MAX(version) FROM flyway_schema_history WHERE success = true")).isEqualTo("6");
        assertThat(columnType("courier_status_cache", "courier_id")).isEqualTo("varchar");
        assertThat(columnType("dispatch_jobs", "courier_id")).isEqualTo("varchar");
        assertThat(columnType("dispatch_assignments", "courier_id")).isEqualTo("varchar");
        assertThat(columnType("dispatch_jobs", "total_fee")).isEqualTo("numeric");
        assertThat(columnType("dispatch_jobs", "zone_code")).isEqualTo("varchar");

        CourierStatusCache cache = new CourierStatusCache();
        cache.setCourierId(COURIER_ID);
        cache.setCourierName("Existing Courier");
        cache.setCourierPhone("+94770000000");
        cache.setIsOnline(true);
        cache.setIsAvailable(true);
        cacheRepository.saveAndFlush(cache);

        DispatchJob job = newJob();
        job.setCourierId(COURIER_ID);
        job.setTotalFee(new BigDecimal("1250.50"));
        job.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        DispatchAssignment assignment = new DispatchAssignment();
        assignment.setCourierId(COURIER_ID);
        assignment.setAttemptNumber(1);
        assignment.setDecision(AssignmentDecision.OFFERED);
        job.addAssignment(assignment);
        DispatchJob saved = jobRepository.saveAndFlush(job);
        entityManager.clear();

        assertThat(cacheRepository.findByCourierIdForUpdate(COURIER_ID)).isPresent();
        DispatchJob loadedJob = jobRepository.findById(saved.getId()).orElseThrow();
        assertThat(loadedJob.getCourierId()).isEqualTo(COURIER_ID);
        assertThat(loadedJob.getTotalFee()).isEqualByComparingTo("1250.50");
        assertThat(loadedJob.getAssignments()).singleElement()
                .extracting(DispatchAssignment::getCourierId)
                .isEqualTo(COURIER_ID);
        assertThat(jobRepository.findByCourierIdAndStatusIn(COURIER_ID, List.of(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE)))
                .extracting(DispatchJob::getId)
                .contains(saved.getId());
        assertThat(jobRepository.countByCourierIdAndStatusIn(COURIER_ID, List.of(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE)))
                .isEqualTo(1);
        assertThat(assignmentRepository.findByCourierIdOrderByOfferedAtDesc(COURIER_ID)).hasSize(1);
        assertThat(text("SELECT total_fee::text FROM dispatch_jobs WHERE id = '" + saved.getId() + "'"))
                .isEqualTo("1250.50");
    }

    @Test
    void storesADirectoryStyleIdWithoutConversion() {
        DispatchJob job = newJob();
        job.setCourierId("cou_001");
        DispatchJob saved = jobRepository.saveAndFlush(job);
        entityManager.clear();

        assertThat(jobRepository.findById(saved.getId()).orElseThrow().getCourierId()).isEqualTo("cou_001");
    }

    @Test
    void insertIfAbsentCreatesTheProjectionOnceAndKeepsTheExistingRow() {
        String courierId = UUID.randomUUID().toString();
        assertThat(cacheRepository.insertIfAbsent(courierId, "Directory Courier", "+94771111111", "CAR", true)).isEqualTo(1);
        assertThat(cacheRepository.insertIfAbsent(courierId, "Other Name", "", "VAN", false)).isZero();
        entityManager.clear();

        CourierStatusCache row = cacheRepository.findById(courierId).orElseThrow();
        assertThat(row.getCourierName()).isEqualTo("Directory Courier");
        assertThat(row.getIsAvailable()).isTrue();
        assertThat(row.getMaxCapacity()).isEqualTo(4);
        assertThat(row.getActiveDeliveriesCount()).isZero();
    }

    @Test
    void v6StampsAnExpiryOnlyOnPendingOffersThatHaveNone() throws Exception {
        // D40: run the migration's own SQL against rows like the restored ones.
        java.time.Instant future = java.time.Instant.now().plusSeconds(60);
        DispatchJob noExpiry = newJob();
        noExpiry.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        DispatchJob withExpiry = newJob();
        withExpiry.setStatus(DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE);
        withExpiry.setOfferExpiresAt(future);
        DispatchJob queued = newJob();
        noExpiry = jobRepository.saveAndFlush(noExpiry);
        withExpiry = jobRepository.saveAndFlush(withExpiry);
        queued = jobRepository.saveAndFlush(queued);
        entityManager.clear();

        String sql;
        try (var in = getClass().getResourceAsStream("/db/migration/V6__stamp_expiry_on_open_offers.sql")) {
            sql = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(entityManager.createNativeQuery(sql).executeUpdate()).isGreaterThanOrEqualTo(1);
        entityManager.clear();

        assertThat(jobRepository.findById(noExpiry.getId()).orElseThrow().getOfferExpiresAt())
                .isNotNull().isBeforeOrEqualTo(java.time.Instant.now());
        assertThat(jobRepository.findById(withExpiry.getId()).orElseThrow().getOfferExpiresAt())
                .isCloseTo(future, org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
        assertThat(jobRepository.findById(queued.getId()).orElseThrow().getOfferExpiresAt()).isNull();
    }

    private DispatchJob newJob() {
        DispatchJob job = new DispatchJob();
        job.setParcelId(UUID.randomUUID());
        job.setTrackingNumber("SWF-SCHEMA-" + UUID.randomUUID());
        job.setMerchantId(UUID.randomUUID());
        job.setPickupStreetAddress("1 Pickup Street");
        job.setPickupCity("Colombo");
        job.setDeliveryStreetAddress("2 Delivery Street");
        job.setDeliveryCity("Kandy");
        job.setParcelWeightKg(new BigDecimal("1.50"));
        job.setStatus(DispatchStatus.PENDING_DISPATCH);
        return job;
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
}
