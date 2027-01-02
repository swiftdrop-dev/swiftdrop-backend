package com.swiftdrop.merchant.dto;

import com.swiftdrop.merchant.entity.CodCollection;
import com.swiftdrop.merchant.entity.CodPayout;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Requests and responses of the cash-on-delivery API. Amounts are LKR. */
public final class CodContracts {

    private CodContracts() {
    }

    /** {@code amount} is the cash counted; it must be everything the courier holds. */
    public record HandInRequest(@NotBlank String courierId, @NotNull @DecimalMin("0.01") BigDecimal amount) {}

    public record HandInResult(String courierId, BigDecimal amount, int orders) {}

    public record CreatePayoutRequest(@NotNull UUID merchantId) {}

    public record MarkPaidRequest(
            @NotBlank(message = "The bank reference is required") @Size(max = 100) String bankReference) {}

    public record CourierBalance(BigDecimal cashInHand, long orders) {}

    /** What a merchant is owed, by where the cash is now. Fees are the delivery fees deducted from it. */
    public record MerchantBalance(BigDecimal withCouriers, BigDecimal readyForPayout, BigDecimal feesOnReady,
                                  BigDecimal inPayouts) {}

    public record CollectionView(UUID id, String merchantOrderRef, String trackingNumber, BigDecimal amount,
                                 BigDecimal fee, BigDecimal net, CodCollection.Status status, Instant collectedAt,
                                 UUID payoutId) {
        public static CollectionView of(CodCollection c) {
            return new CollectionView(c.getId(), c.getMerchantOrderRef(), c.getTrackingNumber(), c.getAmount(),
                    c.getFee(), c.getAmount().subtract(c.getFee()), c.getStatus(), c.getCollectedAt(), c.getPayoutId());
        }
    }

    public record PayoutView(UUID id, UUID merchantId, String businessName, BigDecimal grossAmount,
                             BigDecimal feeAmount, BigDecimal netAmount, int orderCount, CodPayout.Status status,
                             String bankName, String branchName, String accountNumber, String accountHolderName,
                             String bankReference, Instant createdAt, Instant closedAt) {

        /** With the full account number, for the admin who makes the transfer. */
        public static PayoutView forAdmin(CodPayout p) {
            return of(p, p.getAccountNumber());
        }

        public static PayoutView forMerchant(CodPayout p) {
            String number = p.getAccountNumber();
            return of(p, "****" + (number.length() > 4 ? number.substring(number.length() - 4) : ""));
        }

        private static PayoutView of(CodPayout p, String accountNumber) {
            return new PayoutView(p.getId(), p.getMerchant().getId(), p.getMerchant().getBusinessName(),
                    p.getGrossAmount(), p.getFeeAmount(), p.getNetAmount(), p.getOrderCount(), p.getStatus(),
                    p.getBankName(), p.getBranchName(), accountNumber, p.getAccountHolderName(), p.getBankReference(),
                    p.getCreatedAt(), p.getClosedAt());
        }
    }
}
