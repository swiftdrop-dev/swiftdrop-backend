package com.swiftdrop.courier.repository;

import com.swiftdrop.courier.entity.Courier;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CourierRepository extends JpaRepository<Courier, String> {
    Optional<Courier> findByUserId(String userId);
    Optional<Courier> findByEmail(String email);
    long countByAvailableTrue();

    /** Creates the courier's directory entry unless one exists; safe when two requests race. */
    @Modifying
    @Query(value = """
            INSERT INTO couriers (id, user_id, name, email, rating, is_available, deliveries_today, total_deliveries)
            VALUES (:id, :userId, :name, :email, 5.00, false, 0, 0)
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") String id, @Param("userId") String userId,
                       @Param("name") String name, @Param("email") String email);
}

