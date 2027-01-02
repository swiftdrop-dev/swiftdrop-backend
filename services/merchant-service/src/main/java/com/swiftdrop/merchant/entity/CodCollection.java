package com.swiftdrop.merchant.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** The cash one delivered order brought in, from the courier's hand to the merchant's payout. */
@Entity
@Table(name = "cod_collections")
public class CodCollection {

    public enum Status {
        /** The courier holds the cash. */
        COLLECTED,
        /** SwiftDrop holds the cash and owes it to the merchant. */
        HANDED_IN,
        /** Part of a payout that is pending or paid. */
        IN_PAYOUT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private UUID id;

    @Column(name = "order_id", nullable = false, unique = true)
    private UUID orderId;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(name = "tracking_number", nullable = false, length = 100)
    private String trackingNumber;

    @Column(name = "merchant_order_ref", nullable = false, length = 100)
    private String merchantOrderRef;

    @Column(name = "courier_id", nullable = false, length = 128)
    private String courierId;

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** The delivery fee, deducted from the payout. */
    @Column(name = "fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal fee;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.COLLECTED;

    @Column(name = "collected_at", nullable = false)
    private Instant collectedAt;

    @Column(name = "handed_in_at")
    private Instant handedInAt;

    @Column(name = "handed_in_by")
    private UUID handedInBy;

    @Column(name = "payout_id")
    private UUID payoutId;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }

    public UUID getMerchantId() { return merchantId; }
    public void setMerchantId(UUID merchantId) { this.merchantId = merchantId; }

    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }

    public String getMerchantOrderRef() { return merchantOrderRef; }
    public void setMerchantOrderRef(String merchantOrderRef) { this.merchantOrderRef = merchantOrderRef; }

    public String getCourierId() { return courierId; }
    public void setCourierId(String courierId) { this.courierId = courierId; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public BigDecimal getFee() { return fee; }
    public void setFee(BigDecimal fee) { this.fee = fee; }

    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public Instant getCollectedAt() { return collectedAt; }
    public void setCollectedAt(Instant collectedAt) { this.collectedAt = collectedAt; }

    public Instant getHandedInAt() { return handedInAt; }
    public void setHandedInAt(Instant handedInAt) { this.handedInAt = handedInAt; }

    public UUID getHandedInBy() { return handedInBy; }
    public void setHandedInBy(UUID handedInBy) { this.handedInBy = handedInBy; }

    public UUID getPayoutId() { return payoutId; }
    public void setPayoutId(UUID payoutId) { this.payoutId = payoutId; }
}
