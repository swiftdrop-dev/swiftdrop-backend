package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.dto.response.DispatchJobSummaryResponse;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.DispatchZone;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import com.swiftdrop.dispatch.repository.DispatchJobRepository;
import com.swiftdrop.dispatch.repository.DispatchZoneRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class DispatchQueueQueryTest {

    @Autowired
    private DispatchJobService jobService;

    @Autowired
    private DispatchJobRepository jobRepository;

    @Autowired
    private DispatchZoneRepository zoneRepository;

    @Autowired
    private CourierStatusCacheRepository cacheRepository;

    @Test
    void zoneFilterIsAppliedBeforePagination() {
        DispatchZone colombo = zone("ZONE-CMB-CENTRAL");
        DispatchZone kandy = zone("ZONE-KANDY-METRO");
        saveJob(colombo, "SWF-A-1", DispatchStatus.PENDING_DISPATCH, null, new BigDecimal("850.00"));
        saveJob(colombo, "SWF-A-2", DispatchStatus.PENDING_DISPATCH, null, null);
        saveJob(colombo, "SWF-A-3", DispatchStatus.DECLINED, null, new BigDecimal("400.00"));
        saveJob(kandy, "SWF-B-1", DispatchStatus.PENDING_DISPATCH, null, new BigDecimal("100.00"));

        Page<DispatchJobSummaryResponse> first = jobService.getUnassignedJobs("ZONE-CMB-CENTRAL", PageRequest.of(0, 2));
        Page<DispatchJobSummaryResponse> second = jobService.getUnassignedJobs("ZONE-CMB-CENTRAL", PageRequest.of(1, 2));
        Page<DispatchJobSummaryResponse> all = jobService.getUnassignedJobs(null, PageRequest.of(0, 10));

        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.getContent()).hasSize(2);
        assertThat(first.getContent()).allSatisfy(job -> assertThat(job.getZoneCode()).isEqualTo("ZONE-CMB-CENTRAL"));
        assertThat(second.getContent()).hasSize(1);
        assertThat(all.getTotalElements()).isEqualTo(4);

        DispatchJobSummaryResponse located = all.getContent().stream()
                .filter(job -> "SWF-A-1".equals(job.getTrackingNumber()))
                .findFirst()
                .orElseThrow();
        assertThat(located.getPickupLatitude()).isEqualByComparingTo("6.9271000");
        assertThat(located.getDeliveryLongitude()).isEqualByComparingTo("79.8500000");
        assertThat(located.getTotalFee()).isEqualByComparingTo("850.00");
        DispatchJobSummaryResponse unpriced = all.getContent().stream()
                .filter(job -> "SWF-A-2".equals(job.getTrackingNumber()))
                .findFirst()
                .orElseThrow();
        assertThat(unpriced.getTotalFee()).isNull();
    }

    @Test
    void zoneFilterUsesTheBookedZoneCodeEvenWithoutADispatchZoneRow() {
        // D35: zones are owned by pricing-service; dispatch_zones is not populated with them.
        assertThat(zoneRepository.findByZoneCode("ZONE_WP_COLOMBO")).isEmpty();
        jobService.createJob(request("SWF-Z-1", "ZONE_WP_COLOMBO"));
        jobService.createJob(request("SWF-Z-2", " ZONE_WP_COLOMBO "));
        jobService.createJob(request("SWF-Z-3", "ZONE_CP_KANDY"));
        jobService.createJob(request("SWF-Z-4", null));

        Page<DispatchJobSummaryResponse> colombo = jobService.getUnassignedJobs("ZONE_WP_COLOMBO", PageRequest.of(0, 10));
        assertThat(colombo.getTotalElements()).isEqualTo(2);
        assertThat(colombo.getContent())
                .extracting(DispatchJobSummaryResponse::getTrackingNumber)
                .containsExactlyInAnyOrder("SWF-Z-1", "SWF-Z-2");
        assertThat(colombo.getContent()).allSatisfy(job -> assertThat(job.getZoneCode()).isEqualTo("ZONE_WP_COLOMBO"));
        assertThat(jobService.getUnassignedJobs("ZONE_CP_KANDY", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
        assertThat(jobService.getUnassignedJobs(null, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(4);
    }

    @Test
    void searchCoversEveryWaitingJobNotOnlyTheCurrentPage() {
        // D27: the queue page searched only the 20 jobs it had loaded.
        DispatchZone colombo = zone("ZONE-SEARCH");
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 30; i++) {
            saveJob(colombo, "SWF-Q-" + i, DispatchStatus.PENDING_DISPATCH, null, null);
            DispatchJob job = jobRepository.findByTrackingNumber("SWF-Q-" + i).orElseThrow();
            job.setCreatedAt(start.plusSeconds(i));
            if (i == 0) job.setPickupCity("Jaffna");
            if (i == 1) job.setDeliveryCity("Hambantota");
            jobRepository.save(job);
        }
        saveJob(colombo, "SWF-Q-DONE", DispatchStatus.ACCEPTED, "courier-1", null);

        Page<DispatchJobSummaryResponse> firstPage = jobService.getUnassignedJobs(null, null, PageRequest.of(0, 20));
        assertThat(firstPage.getContent().get(0).getTrackingNumber()).as("newest first").isEqualTo("SWF-Q-29");
        assertThat(firstPage.getContent()).extracting(DispatchJobSummaryResponse::getTrackingNumber).doesNotContain("SWF-Q-0");

        assertThat(jobService.getUnassignedJobs(null, " swf-q-0 ", PageRequest.of(0, 20)).getContent())
                .extracting(DispatchJobSummaryResponse::getTrackingNumber).containsExactly("SWF-Q-0");
        assertThat(jobService.getUnassignedJobs("ZONE-SEARCH", "JAFFNA", PageRequest.of(0, 20)).getContent())
                .extracting(DispatchJobSummaryResponse::getTrackingNumber).containsExactly("SWF-Q-0");
        assertThat(jobService.getUnassignedJobs(null, "hambantota", PageRequest.of(0, 20)).getContent())
                .extracting(DispatchJobSummaryResponse::getTrackingNumber).containsExactly("SWF-Q-1");
        assertThat(jobService.getUnassignedJobs("ZONE-OTHER", "jaffna", PageRequest.of(0, 20)).getTotalElements()).isZero();
        assertThat(jobService.getUnassignedJobs(null, "swf-q-done", PageRequest.of(0, 20)).getTotalElements())
                .as("assigned jobs are not in the queue").isZero();
        assertThat(jobService.getUnassignedJobs(null, "%", PageRequest.of(0, 20)).getTotalElements()).as("wildcards are literal").isZero();
        assertThat(jobService.getUnassignedJobs(null, "", PageRequest.of(1, 20)).getContent()).hasSize(10);
    }

    private static com.swiftdrop.dispatch.dto.request.CreateDispatchJobRequest request(String trackingNumber, String zoneCode) {
        var request = new com.swiftdrop.dispatch.dto.request.CreateDispatchJobRequest();
        request.setParcelId(UUID.randomUUID());
        request.setTrackingNumber(trackingNumber);
        request.setMerchantId(UUID.randomUUID());
        request.setZoneCode(zoneCode);
        request.setPickupStreetAddress("1 Pickup Street");
        request.setPickupCity("Colombo");
        request.setDeliveryStreetAddress("2 Delivery Street");
        request.setDeliveryCity("Kandy");
        request.setParcelWeightKg(new BigDecimal("1.50"));
        return request;
    }

    @Test
    void activeAssignmentsIncludeJobsBeyondTheFirstHundred() {
        for (int index = 0; index < 101; index++) {
            saveJob(null, "SWF-ACTIVE-" + index, DispatchStatus.ACCEPTED,
                    String.format("00000000-0000-4000-8000-%012d", index), null);
        }
        saveJob(null, "SWF-DONE", DispatchStatus.COMPLETED, "00000000-0000-4000-8000-000000000999", null);

        assertThat(jobService.getActiveAssignments()).hasSize(101);
        assertThat(jobService.getActiveAssignments())
                .extracting(DispatchJobSummaryResponse::getTrackingNumber)
                .contains("SWF-ACTIVE-0", "SWF-ACTIVE-100")
                .doesNotContain("SWF-DONE");
    }

    @Test
    void activeAssignmentUsesFreshCourierLocationAndLeavesMissingLocationEmpty() {
        String locatedCourier = "44444444-4444-4444-8444-444444444444";
        String staleCourier = "55555555-5555-4555-8555-555555555555";
        saveJob(null, "SWF-LOCATED", DispatchStatus.IN_PROGRESS, locatedCourier, new BigDecimal("500.00"));
        saveJob(null, "SWF-STALE", DispatchStatus.ACCEPTED, staleCourier, null);
        cacheRepository.save(cache(locatedCourier, new BigDecimal("6.9100000"), new BigDecimal("79.8600000"), Instant.now()));
        cacheRepository.save(cache(staleCourier, new BigDecimal("6.9000000"), new BigDecimal("79.8500000"), Instant.now().minus(20, ChronoUnit.MINUTES)));

        DispatchJobSummaryResponse located = jobService.getActiveAssignments().stream()
                .filter(job -> "SWF-LOCATED".equals(job.getTrackingNumber()))
                .findFirst()
                .orElseThrow();
        DispatchJobSummaryResponse stale = jobService.getActiveAssignments().stream()
                .filter(job -> "SWF-STALE".equals(job.getTrackingNumber()))
                .findFirst()
                .orElseThrow();

        assertThat(located.getCourierLatitude()).isEqualByComparingTo("6.9100000");
        assertThat(located.getCourierLongitude()).isEqualByComparingTo("79.8600000");
        assertThat(located.getTotalFee()).isEqualByComparingTo("500.00");
        assertThat(stale.getCourierLatitude()).isNull();
        assertThat(stale.getCourierLongitude()).isNull();
        assertThat(stale.getTotalFee()).isNull();
    }

    private CourierStatusCache cache(String courierId, BigDecimal latitude, BigDecimal longitude, Instant updatedAt) {
        CourierStatusCache cache = new CourierStatusCache();
        cache.setCourierId(courierId);
        cache.setCourierName("Courier " + courierId);
        cache.setCourierPhone("+94770000000");
        cache.setIsOnline(true);
        cache.setIsAvailable(true);
        cache.setCurrentLatitude(latitude);
        cache.setCurrentLongitude(longitude);
        cache.setLastLocationUpdatedAt(updatedAt);
        return cache;
    }

    @Test
    void expiredOfferQueryIncludesOffersWithoutAnExpiryFirst() {
        // D40: offers from before the offer window have no expiry and were never swept.
        DispatchZone zone = zone("ZONE-D40");
        Instant now = Instant.now();
        saveJob(zone, "SWF-D40-NULL", DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE, "courier-1", null);
        saveJob(zone, "SWF-D40-PAST", DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE, "courier-2", null);
        saveJob(zone, "SWF-D40-FUTURE", DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE, "courier-3", null);
        saveJob(zone, "SWF-D40-ACCEPTED", DispatchStatus.ACCEPTED, "courier-4", null);
        setExpiry("SWF-D40-PAST", now.minus(5, ChronoUnit.MINUTES));
        setExpiry("SWF-D40-FUTURE", now.plus(1, ChronoUnit.MINUTES));
        setExpiry("SWF-D40-ACCEPTED", null);

        assertThat(jobRepository.findExpiredOffers(now, PageRequest.of(0, 50)))
                .extracting(DispatchJob::getTrackingNumber)
                .containsExactly("SWF-D40-NULL", "SWF-D40-PAST");
    }

    private void setExpiry(String trackingNumber, Instant expiresAt) {
        DispatchJob job = jobRepository.findByTrackingNumber(trackingNumber).orElseThrow();
        job.setOfferExpiresAt(expiresAt);
        jobRepository.save(job);
    }

    private DispatchZone zone(String code) {
        DispatchZone zone = new DispatchZone();
        zone.setZoneCode(code);
        zone.setZoneName(code);
        zone.setCenterLatitude(new BigDecimal("6.9271000"));
        zone.setCenterLongitude(new BigDecimal("79.8612000"));
        zone.setRadiusKm(new BigDecimal("10.00"));
        zone.setIsActive(true);
        return zoneRepository.save(zone);
    }

    private void saveJob(DispatchZone zone, String trackingNumber, DispatchStatus status, String courierId, BigDecimal totalFee) {
        DispatchJob job = new DispatchJob();
        job.setParcelId(UUID.randomUUID());
        job.setTrackingNumber(trackingNumber);
        job.setMerchantId(UUID.randomUUID());
        job.setZone(zone);
        job.setCourierId(courierId);
        job.setPickupStreetAddress("1 Pickup Street");
        job.setPickupCity("Colombo");
        job.setPickupLatitude(new BigDecimal("6.9271000"));
        job.setPickupLongitude(new BigDecimal("79.8612000"));
        job.setDeliveryStreetAddress("2 Delivery Street");
        job.setDeliveryCity("Kandy");
        job.setDeliveryLatitude(new BigDecimal("7.2906000"));
        job.setDeliveryLongitude(new BigDecimal("79.8500000"));
        job.setParcelWeightKg(new BigDecimal("1.50"));
        job.setTotalFee(totalFee);
        job.setStatus(status);
        jobRepository.save(job);
    }
}
