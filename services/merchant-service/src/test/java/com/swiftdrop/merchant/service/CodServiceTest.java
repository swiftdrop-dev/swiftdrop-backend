package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.dto.CodContracts.PayoutView;
import com.swiftdrop.merchant.entity.CodPayout;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantBankAccount;
import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.entity.enums.BusinessType;
import com.swiftdrop.merchant.entity.enums.MerchantStatus;
import com.swiftdrop.merchant.exception.InvalidStateTransitionException;
import com.swiftdrop.merchant.repository.CodCollectionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Follows the cash: courier, then SwiftDrop, then the merchant's bank account. No rupee twice, none lost. */
@DataJpaTest
@Import(CodService.class)
class CodServiceTest {

    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID COURIER = UUID.randomUUID();

    @Autowired
    CodService cod;
    @Autowired
    CodCollectionRepository collections;
    @Autowired
    TestEntityManager db;

    private Merchant merchant;

    @BeforeEach
    void anApprovedMerchant() {
        merchant = new Merchant();
        merchant.setUserId(UUID.randomUUID());
        merchant.setBusinessName("Lanka Shop");
        merchant.setRegistrationNumber("PV-COD");
        merchant.setBusinessType(BusinessType.INDIVIDUAL);
        merchant.setStatus(MerchantStatus.APPROVED);
        db.persistAndFlush(merchant);
    }

    private Map<String, Object> delivered(String parcelId, String amount, String fee) {
        MerchantOrder order = new MerchantOrder();
        order.setMerchant(merchant);
        order.setMerchantOrderRef("REF-" + parcelId);
        order.setTrackingNumber("SWF-" + parcelId);
        order.setParcelId(parcelId);
        order.setRecipientName("Alice");
        order.setRecipientPhone("+94770000000");
        order.setRecipientAddress("Drop St, Galle");
        order.setPickupAddress("Pickup St, Colombo");
        order.setWeightKg(BigDecimal.ONE);
        order.setDeliveryFee(new BigDecimal(fee));
        order.setCodAmount(new BigDecimal(amount));
        db.persistAndFlush(order);
        return new HashMap<>(Map.of("eventType", "PARCEL_DELIVERED", "parcelId", parcelId, "codAmount", amount,
                "courierId", COURIER.toString(), "occurredAt", "2027-01-02T08:00:00Z"));
    }

    private void addBankAccount() {
        MerchantBankAccount account = new MerchantBankAccount();
        account.setMerchant(merchant);
        account.setBankName("Test Bank");
        account.setBranchName("Galle");
        account.setAccountNumber("1234567890");
        account.setAccountHolderName("Lanka Shop");
        db.persistAndFlush(account);
    }

    @Test
    void cashGoesFromTheCourierToThePaidPayoutLessTheFees() {
        cod.recordCollection(delivered("p1", "2500.00", "450.00"));
        cod.recordCollection(delivered("p2", "1000.00", "350.00"));
        assertThat(cod.courierBalance(COURIER).cashInHand()).isEqualByComparingTo("3500");
        assertThat(cod.cashWithCouriers()).singleElement().satisfies(c -> assertThat(c.orders()).isEqualTo(2));
        assertThat(cod.merchantBalance(merchant.getId()).withCouriers()).isEqualByComparingTo("3500");

        cod.handIn(COURIER.toString(), new BigDecimal("3500"), ADMIN);
        db.flush();
        assertThat(cod.courierBalance(COURIER).cashInHand()).isEqualByComparingTo("0");
        assertThat(cod.payableByMerchant()).singleElement()
                .satisfies(p -> assertThat(p.fees()).isEqualByComparingTo("800"));

        addBankAccount();
        PayoutView payout = cod.createPayout(merchant.getId(), ADMIN);
        db.flush();
        assertThat(payout.netAmount()).isEqualByComparingTo("2700");
        assertThat(cod.payableByMerchant()).isEmpty();
        assertThatThrownBy(() -> cod.createPayout(merchant.getId(), ADMIN))
                .isInstanceOf(InvalidStateTransitionException.class);

        assertThat(cod.markPaid(payout.id(), " TRX-1 ", ADMIN).bankReference()).isEqualTo("TRX-1");
        assertThatThrownBy(() -> cod.markPaid(payout.id(), "TRX-2", ADMIN))
                .isInstanceOf(InvalidStateTransitionException.class);
        assertThat(cod.merchantPayouts(merchant.getId(), PageRequest.of(0, 20)).getContent()).singleElement()
                .satisfies(p -> {
                    assertThat(p.status()).isEqualTo(CodPayout.Status.PAID);
                    assertThat(p.accountNumber()).isEqualTo("****7890");
                });
    }

    @Test
    void aRedeliveredEventIsRecordedOnceAndOrdersWithoutCashNotAtAll() {
        Map<String, Object> event = delivered("p1", "2500.00", "450.00");
        cod.recordCollection(event);
        cod.recordCollection(event);
        assertThat(collections.count()).isEqualTo(1);

        event.remove("codAmount");
        cod.recordCollection(event);
        assertThat(collections.count()).isEqualTo(1);
    }

    @Test
    void cashThatCannotBeAttributedFailsInsteadOfDisappearing() {
        Map<String, Object> event = delivered("p1", "2500.00", "450.00");
        event.put("parcelId", "unknown");
        assertThatThrownBy(() -> cod.recordCollection(event)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aHandInMustMatchTheCashHeld() {
        cod.recordCollection(delivered("p1", "2500.00", "450.00"));
        assertThatThrownBy(() -> cod.handIn(COURIER.toString(), new BigDecimal("2400"), ADMIN))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("2500.00");
        assertThat(cod.courierBalance(COURIER).cashInHand()).isEqualByComparingTo("2500");
    }

    @Test
    void aPayoutNeedsABankAccountAndACancelledOneCanBePreparedAgain() {
        cod.recordCollection(delivered("p1", "2500.00", "450.00"));
        cod.handIn(COURIER.toString(), new BigDecimal("2500.00"), ADMIN);
        db.flush();
        assertThatThrownBy(() -> cod.createPayout(merchant.getId(), ADMIN)).hasMessageContaining("bank account");

        addBankAccount();
        PayoutView first = cod.createPayout(merchant.getId(), ADMIN);
        db.flush();
        cod.cancelPayout(first.id(), ADMIN);
        db.flush();
        assertThat(cod.createPayout(merchant.getId(), ADMIN).netAmount()).isEqualByComparingTo("2050");
        assertThatThrownBy(() -> cod.markPaid(first.id(), "TRX", ADMIN))
                .isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void feesHigherThanTheCashAreNotPaidOut() {
        addBankAccount();
        cod.recordCollection(delivered("p1", "300.00", "450.00"));
        cod.handIn(COURIER.toString(), new BigDecimal("300.00"), ADMIN);
        db.flush();
        assertThatThrownBy(() -> cod.createPayout(merchant.getId(), ADMIN))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("fees");
    }
}
