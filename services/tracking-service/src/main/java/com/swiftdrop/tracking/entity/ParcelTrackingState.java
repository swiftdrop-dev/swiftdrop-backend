package com.swiftdrop.tracking.entity;

import java.time.Instant;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;


@Entity
@Table(name = "parcel_tracking_state", schema = "public")
public class ParcelTrackingState {

    // Statuses during which the courier is physically carrying the parcel and location is shared
    public static final Set<String> LOCATION_SHARING_STATUSES = Set.of("picked_up", "in_transit", "out_for_delivery");

    public static final Set<String> TERMINAL_STATUSES = Set.of("delivered", "cancelled", "returned");

    @Id
    @Column(name = "tracking_number", nullable = false, length = 64)
    private String trackingNumber;

    @Column(name = "parcel_id", nullable = false, length = 64)
    private String parcelId;

    @Column(name = "customer_id", length = 64)
    private String customerId;

    @Column(name = "courier_id", length = 64)
    private String courierId;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "status_updated_at", nullable = false)
    private Instant statusUpdatedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ParcelTrackingState() {
    }

    public ParcelTrackingState(String trackingNumber, String parcelId) {
        this.trackingNumber = trackingNumber;
        this.parcelId = parcelId;
    }

    public boolean isSharingLocation() {
        return courierId != null && status != null && LOCATION_SHARING_STATUSES.contains(status);
    }

    public boolean isTerminal() {
        return status != null && TERMINAL_STATUSES.contains(status);
    }

    public String getTrackingNumber() { return trackingNumber; }

    public String getParcelId() { return parcelId; }

    public void setParcelId(String parcelId) { this.parcelId = parcelId; }

    public String getCustomerId() { return customerId; }

    public void setCustomerId(String customerId) { this.customerId = customerId; }

    public String getCourierId() { return courierId; }

    public void setCourierId(String courierId) { this.courierId = courierId; }

    public String getStatus() { return status; }

    public void setStatus(String status) { this.status = status; }

    public Instant getStatusUpdatedAt() { return statusUpdatedAt; }

    public void setStatusUpdatedAt(Instant statusUpdatedAt) { this.statusUpdatedAt = statusUpdatedAt; }

    public Instant getUpdatedAt() { return updatedAt; }

    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
