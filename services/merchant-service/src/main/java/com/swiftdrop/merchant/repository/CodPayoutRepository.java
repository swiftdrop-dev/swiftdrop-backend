package com.swiftdrop.merchant.repository;

import com.swiftdrop.merchant.entity.CodPayout;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CodPayoutRepository extends JpaRepository<CodPayout, UUID> {

    @EntityGraph(attributePaths = "merchant")
    Page<CodPayout> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @EntityGraph(attributePaths = "merchant")
    Page<CodPayout> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from CodPayout p where p.id = :id")
    Optional<CodPayout> lockById(@Param("id") UUID id);
}
