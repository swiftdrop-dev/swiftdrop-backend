package com.swiftdrop.dispatch.repository;

import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.entity.enums.VehicleType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CourierStatusCacheRepository extends JpaRepository<CourierStatusCache, String> {

    List<CourierStatusCache> findByIsOnlineTrueAndIsAvailableTrue();

    List<CourierStatusCache> findByIsOnlineTrueAndIsAvailableTrueAndVehicleType(VehicleType vehicleType);

    /**
     * Creates the projection row for a directory courier if it does not exist yet. Concurrent
     * callers are safe: the loser of the race inserts nothing and then locks the winner's row.
     */
    @Modifying
    @Query(value = """
            INSERT INTO courier_status_cache (courier_id, courier_name, courier_phone, vehicle_type,
                                              is_online, is_available, last_sync_at)
            VALUES (:courierId, :courierName, :courierPhone, :vehicleType, :available, :available, CURRENT_TIMESTAMP)
            ON CONFLICT (courier_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("courierId") String courierId,
                       @Param("courierName") String courierName,
                       @Param("courierPhone") String courierPhone,
                       @Param("vehicleType") String vehicleType,
                       @Param("available") boolean available);

    /** Only the capacity, so a later locked read of the row is not answered from a copy loaded before the lock. */
    @Query("select c.maxCapacity from CourierStatusCache c where c.courierId = :courierId")
    Optional<Integer> findMaxCapacity(@Param("courierId") String courierId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CourierStatusCache c where c.courierId = :courierId")
    Optional<CourierStatusCache> findByCourierIdForUpdate(@Param("courierId") String courierId);
}
