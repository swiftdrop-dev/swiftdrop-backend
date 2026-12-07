package com.swiftdrop.dispatch.repository;

import com.swiftdrop.dispatch.entity.DispatchJob;
import com.swiftdrop.dispatch.entity.enums.DispatchStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DispatchJobRepository extends JpaRepository<DispatchJob, UUID> {

    Optional<DispatchJob> findByParcelId(UUID parcelId);

    Optional<DispatchJob> findByTrackingNumber(String trackingNumber);

    boolean existsByParcelId(UUID parcelId);

    Page<DispatchJob> findByStatus(DispatchStatus status, Pageable pageable);

    Page<DispatchJob> findByStatusIn(Collection<DispatchStatus> statuses, Pageable pageable);

    List<DispatchJob> findByStatusIn(Collection<DispatchStatus> statuses);

    /**
     * Pending offers whose window has closed, or that never had one (D40: rows from before the offer window
     * existed), oldest first so stuck rows cannot starve real expiries.
     */
    @Query("""
            select j from DispatchJob j
            where j.status = com.swiftdrop.dispatch.entity.enums.DispatchStatus.ASSIGNED_PENDING_ACCEPTANCE
              and (j.offerExpiresAt is null or j.offerExpiresAt < :now)
            order by j.offerExpiresAt asc nulls first, j.id asc""")
    List<DispatchJob> findExpiredOffers(@Param("now") Instant now, Pageable pageable);

    /** D13: auto-dispatch only considers jobs with a pickup pin, oldest first (unpinned jobs never block the batch). */
    Page<DispatchJob> findByStatusInAndPickupLatitudeIsNotNullAndPickupLongitudeIsNotNullOrderByCreatedAtAsc(
            Collection<DispatchStatus> statuses, Pageable pageable);

    List<DispatchJob> findByCourierIdAndStatusIn(String courierId, Collection<DispatchStatus> statuses);

    long countByCourierIdAndStatusIn(String courierId, Collection<DispatchStatus> statuses);

    boolean existsByCourierIdAndStatusInAndIdNot(String courierId, Collection<DispatchStatus> statuses, UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from DispatchJob j where j.id = :id")
    Optional<DispatchJob> findByIdForUpdate(@Param("id") UUID id);

    @Query(
            value = """
                    select j from DispatchJob j
                    where j.status in :statuses
                      and (:zoneCode is null or j.zoneCode = :zoneCode)
                      and (lower(j.trackingNumber) like :pattern escape '\\'
                           or lower(j.pickupCity) like :pattern escape '\\'
                           or lower(j.deliveryCity) like :pattern escape '\\')
                    """,
            countQuery = """
                    select count(j) from DispatchJob j
                    where j.status in :statuses
                      and (:zoneCode is null or j.zoneCode = :zoneCode)
                      and (lower(j.trackingNumber) like :pattern escape '\\'
                           or lower(j.pickupCity) like :pattern escape '\\'
                           or lower(j.deliveryCity) like :pattern escape '\\')
                    """
    )
    Page<DispatchJob> findUnassignedByZone(@Param("statuses") Collection<DispatchStatus> statuses,
                                           @Param("zoneCode") String zoneCode,
                                           @Param("pattern") String pattern,
                                           Pageable pageable);

    long countByStatus(DispatchStatus status);
}
