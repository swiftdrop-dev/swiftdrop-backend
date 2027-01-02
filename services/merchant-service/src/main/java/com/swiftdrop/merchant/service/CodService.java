package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.dto.CodContracts.CollectionView;
import com.swiftdrop.merchant.dto.CodContracts.CourierBalance;
import com.swiftdrop.merchant.dto.CodContracts.HandInResult;
import com.swiftdrop.merchant.dto.CodContracts.MerchantBalance;
import com.swiftdrop.merchant.dto.CodContracts.PayoutView;
import com.swiftdrop.merchant.entity.CodCollection;
import com.swiftdrop.merchant.entity.CodPayout;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantBankAccount;
import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.exception.InvalidStateTransitionException;
import com.swiftdrop.merchant.exception.ResourceNotFoundException;
import com.swiftdrop.merchant.repository.CodCollectionRepository;
import com.swiftdrop.merchant.repository.CodCollectionRepository.CourierCash;
import com.swiftdrop.merchant.repository.CodCollectionRepository.MerchantPayable;
import com.swiftdrop.merchant.repository.CodCollectionRepository.StatusTotal;
import com.swiftdrop.merchant.repository.CodPayoutRepository;
import com.swiftdrop.merchant.repository.MerchantBankAccountRepository;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Cash on delivery: what couriers collected, what they handed in, and what was paid out to merchants. */
@Service
public class CodService {

    private static final Logger log = LoggerFactory.getLogger(CodService.class);

    private final CodCollectionRepository collections;
    private final CodPayoutRepository payouts;
    private final MerchantOrderRepository orders;
    private final MerchantRepository merchants;
    private final MerchantBankAccountRepository bankAccounts;

    public CodService(CodCollectionRepository collections, CodPayoutRepository payouts, MerchantOrderRepository orders,
                      MerchantRepository merchants, MerchantBankAccountRepository bankAccounts) {
        this.collections = collections;
        this.payouts = payouts;
        this.orders = orders;
        this.merchants = merchants;
        this.bankAccounts = bankAccounts;
    }

    /**
     * Records the cash from a PARCEL_DELIVERED event, once per order however often the event arrives. Fails rather
     * than skip an incomplete event: it then reaches the dead-letter queue instead of losing track of money.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCollection(Map<String, Object> event) {
        Object amount = event.get("codAmount");
        if (amount == null || !"PARCEL_DELIVERED".equals(event.get("eventType"))) {
            return;
        }
        // Locking the order makes a concurrent redelivery wait, then see the collection.
        List<MerchantOrder> found = orders.lockByParcelId(String.valueOf(event.get("parcelId")));
        if (found.isEmpty()) {
            throw new IllegalStateException("No merchant order for the cash collected on parcel " + event.get("parcelId"));
        }
        MerchantOrder order = found.get(0);
        if (collections.existsByOrderId(order.getId())) {
            return;
        }
        Object courierId = event.get("courierId");
        if (courierId == null) {
            throw new IllegalStateException("No courier for the cash collected on order " + order.getId());
        }
        CodCollection collection = new CodCollection();
        collection.setOrderId(order.getId());
        collection.setMerchantId(order.getMerchant().getId());
        collection.setTrackingNumber(order.getTrackingNumber());
        collection.setMerchantOrderRef(order.getMerchantOrderRef());
        collection.setCourierId(courierId.toString());
        collection.setAmount(new BigDecimal(amount.toString()).setScale(2, RoundingMode.HALF_UP));
        collection.setFee(order.getDeliveryFee());
        collection.setCollectedAt(event.get("occurredAt") == null
                ? Instant.now() : Instant.parse(event.get("occurredAt").toString()));
        collections.save(collection);
    }

    @Transactional(readOnly = true)
    public List<CourierCash> cashWithCouriers() {
        return collections.cashWithCouriers();
    }

    /** Takes in everything the courier holds. A different amount means cash is missing or the page was out of date. */
    @Transactional
    public HandInResult handIn(String courierId, BigDecimal counted, UUID adminId) {
        List<CodCollection> held = collections.lockByCourier(courierId, CodCollection.Status.COLLECTED);
        BigDecimal due = sum(held, CodCollection::getAmount);
        if (held.isEmpty() || due.compareTo(counted) != 0) {
            throw new InvalidStateTransitionException("The courier holds LKR " + due.toPlainString()
                    + ", not LKR " + counted.toPlainString() + ". Refresh and count again.");
        }
        Instant now = Instant.now();
        for (CodCollection collection : held) {
            collection.setStatus(CodCollection.Status.HANDED_IN);
            collection.setHandedInAt(now);
            collection.setHandedInBy(adminId);
        }
        log.info("Courier [{}] handed in LKR {} for {} orders to admin [{}]", courierId, due, held.size(), adminId);
        return new HandInResult(courierId, due, held.size());
    }

    @Transactional(readOnly = true)
    public List<MerchantPayable> payableByMerchant() {
        return collections.payableByMerchant();
    }

    /** Prepares one transfer of everything handed in for the merchant, less the delivery fees. */
    @Transactional
    public PayoutView createPayout(UUID merchantId, UUID adminId) {
        Merchant merchant = merchants.findById(merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Merchant not found: " + merchantId));
        List<CodCollection> ready = collections.lockByMerchant(merchantId, CodCollection.Status.HANDED_IN);
        if (ready.isEmpty()) {
            throw new InvalidStateTransitionException("This merchant has no cash ready for payout");
        }
        MerchantBankAccount account = bankAccounts.findByMerchantId(merchantId).stream()
                .max(Comparator.comparing(MerchantBankAccount::getUpdatedAt))
                .orElseThrow(() -> new InvalidStateTransitionException("This merchant has not added a bank account"));
        BigDecimal gross = sum(ready, CodCollection::getAmount);
        BigDecimal fees = sum(ready, CodCollection::getFee);
        if (gross.compareTo(fees) <= 0) {
            throw new InvalidStateTransitionException("The delivery fees are not covered by the cash collected yet");
        }

        CodPayout payout = new CodPayout();
        payout.setMerchant(merchant);
        payout.setGrossAmount(gross);
        payout.setFeeAmount(fees);
        payout.setNetAmount(gross.subtract(fees));
        payout.setOrderCount(ready.size());
        payout.setBankName(account.getBankName());
        payout.setBranchName(account.getBranchName());
        payout.setAccountNumber(account.getAccountNumber());
        payout.setAccountHolderName(account.getAccountHolderName());
        payout.setCreatedBy(adminId);
        payout.setCreatedAt(Instant.now());
        CodPayout saved = payouts.saveAndFlush(payout);
        for (CodCollection collection : ready) {
            collection.setStatus(CodCollection.Status.IN_PAYOUT);
            collection.setPayoutId(saved.getId());
        }
        return PayoutView.forAdmin(saved);
    }

    @Transactional
    public PayoutView markPaid(UUID payoutId, String bankReference, UUID adminId) {
        CodPayout payout = pendingPayout(payoutId);
        payout.setBankReference(bankReference.trim());
        close(payout, CodPayout.Status.PAID, adminId);
        return PayoutView.forAdmin(payout);
    }

    /** For a transfer that was not made, for example to a wrong account; its cash is ready for payout again. */
    @Transactional
    public PayoutView cancelPayout(UUID payoutId, UUID adminId) {
        CodPayout payout = pendingPayout(payoutId);
        for (CodCollection collection : collections.findByPayoutId(payoutId)) {
            collection.setStatus(CodCollection.Status.HANDED_IN);
            collection.setPayoutId(null);
        }
        close(payout, CodPayout.Status.CANCELLED, adminId);
        return PayoutView.forAdmin(payout);
    }

    @Transactional(readOnly = true)
    public Page<PayoutView> allPayouts(Pageable pageable) {
        return payouts.findAllByOrderByCreatedAtDesc(pageable).map(PayoutView::forAdmin);
    }

    @Transactional(readOnly = true)
    public Page<PayoutView> merchantPayouts(UUID merchantId, Pageable pageable) {
        return payouts.findByMerchantIdOrderByCreatedAtDesc(merchantId, pageable).map(PayoutView::forMerchant);
    }

    @Transactional(readOnly = true)
    public Page<CollectionView> merchantCollections(UUID merchantId, Pageable pageable) {
        return collections.findByMerchantIdOrderByCollectedAtDesc(merchantId, pageable).map(CollectionView::of);
    }

    @Transactional(readOnly = true)
    public MerchantBalance merchantBalance(UUID merchantId) {
        List<StatusTotal> totals = collections.totalsForMerchant(merchantId);
        return new MerchantBalance(
                total(totals, CodCollection.Status.COLLECTED, StatusTotal::gross),
                total(totals, CodCollection.Status.HANDED_IN, StatusTotal::gross),
                total(totals, CodCollection.Status.HANDED_IN, StatusTotal::fees),
                total(totals, CodCollection.Status.IN_PAYOUT, StatusTotal::gross));
    }

    @Transactional(readOnly = true)
    public CourierBalance courierBalance(UUID courierId) {
        return collections.totalsForCourier(courierId.toString()).stream()
                .filter(t -> t.status() == CodCollection.Status.COLLECTED)
                .findFirst()
                .map(t -> new CourierBalance(t.gross(), t.orders()))
                .orElse(new CourierBalance(BigDecimal.ZERO, 0));
    }

    private CodPayout pendingPayout(UUID payoutId) {
        CodPayout payout = payouts.lockById(payoutId)
                .orElseThrow(() -> new ResourceNotFoundException("Payout not found: " + payoutId));
        if (payout.getStatus() != CodPayout.Status.PENDING) {
            throw new InvalidStateTransitionException("This payout is already " + payout.getStatus());
        }
        return payout;
    }

    private static void close(CodPayout payout, CodPayout.Status status, UUID adminId) {
        payout.setStatus(status);
        payout.setClosedBy(adminId);
        payout.setClosedAt(Instant.now());
    }

    private static BigDecimal total(List<StatusTotal> totals, CodCollection.Status status,
                                    Function<StatusTotal, BigDecimal> value) {
        return totals.stream().filter(t -> t.status() == status).map(value).findFirst().orElse(BigDecimal.ZERO);
    }

    private static BigDecimal sum(List<CodCollection> rows, Function<CodCollection, BigDecimal> value) {
        return rows.stream().map(value).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
