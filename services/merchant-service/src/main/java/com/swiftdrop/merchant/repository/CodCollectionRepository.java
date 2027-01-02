package com.swiftdrop.merchant.repository;

import com.swiftdrop.merchant.entity.CodCollection;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface CodCollectionRepository extends JpaRepository<CodCollection, UUID> {

    record CourierCash(String courierId, BigDecimal amount, long orders, Instant oldestCollectedAt) {}

    record MerchantPayable(UUID merchantId, String businessName, BigDecimal gross, BigDecimal fees, long orders) {}

    record StatusTotal(CodCollection.Status status, BigDecimal gross, BigDecimal fees, long orders) {}

    boolean existsByOrderId(UUID orderId);

    Page<CodCollection> findByMerchantIdOrderByCollectedAtDesc(UUID merchantId, Pageable pageable);

    List<CodCollection> findByPayoutId(UUID payoutId);

    /** Locked, so the same cash cannot be handed in, or paid out, twice. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CodCollection c where c.courierId = :courierId and c.status = :status order by c.id")
    List<CodCollection> lockByCourier(@Param("courierId") String courierId, @Param("status") CodCollection.Status status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CodCollection c where c.merchantId = :merchantId and c.status = :status order by c.id")
    List<CodCollection> lockByMerchant(@Param("merchantId") UUID merchantId, @Param("status") CodCollection.Status status);

    @Query("""
            select new com.swiftdrop.merchant.repository.CodCollectionRepository$CourierCash(
                c.courierId, sum(c.amount), count(c), min(c.collectedAt))
            from CodCollection c where c.status = com.swiftdrop.merchant.entity.CodCollection.Status.COLLECTED
            group by c.courierId order by min(c.collectedAt)""")
    List<CourierCash> cashWithCouriers();

    @Query("""
            select new com.swiftdrop.merchant.repository.CodCollectionRepository$MerchantPayable(
                m.id, m.businessName, sum(c.amount), sum(c.fee), count(c))
            from CodCollection c join Merchant m on m.id = c.merchantId
            where c.status = com.swiftdrop.merchant.entity.CodCollection.Status.HANDED_IN
            group by m.id, m.businessName order by m.businessName""")
    List<MerchantPayable> payableByMerchant();

    @Query("""
            select new com.swiftdrop.merchant.repository.CodCollectionRepository$StatusTotal(
                c.status, sum(c.amount), sum(c.fee), count(c))
            from CodCollection c where c.merchantId = :merchantId group by c.status""")
    List<StatusTotal> totalsForMerchant(@Param("merchantId") UUID merchantId);

    @Query("""
            select new com.swiftdrop.merchant.repository.CodCollectionRepository$StatusTotal(
                c.status, sum(c.amount), sum(c.fee), count(c))
            from CodCollection c where c.courierId = :courierId group by c.status""")
    List<StatusTotal> totalsForCourier(@Param("courierId") String courierId);
}
