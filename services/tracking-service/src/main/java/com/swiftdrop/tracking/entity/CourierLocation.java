package com.swiftdrop.tracking.entity;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

// Last-known position of a courier on an active delivery. No history is kept
@Entity
@Table(name = "courier_locations", schema = "public")
public class CourierLocation {

    @Id
    @Column(name = "courier_id", nullable = false, length = 64)
    private String courierId;

    @Column(name = "latitude", nullable = false, precision = 9, scale = 6)
    private BigDecimal latitude;

    @Column(name = "longitude", nullable = false, precision = 9, scale = 6)
    private BigDecimal longitude;

    @Column(name = "accuracy_m")
    private Double accuracyMeters;

    @Column(name = "heading_deg")
    private Double headingDegrees;

    @Column(name = "speed_mps")
    private Double speedMps;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CourierLocation() {
    }

    public CourierLocation(String courierId) {
        this.courierId = courierId;
    }

    public void update(BigDecimal latitude, BigDecimal longitude, Double accuracyMeters, Double headingDegrees,
                       Double speedMps, Instant recordedAt, Instant updatedAt) {
        this.latitude = latitude;
        this.longitude = longitude;
        this.accuracyMeters = accuracyMeters;
        this.headingDegrees = headingDegrees;
        this.speedMps = speedMps;
        this.recordedAt = recordedAt;
        this.updatedAt = updatedAt;
    }

    public String getCourierId() { return courierId; }

    public BigDecimal getLatitude() { return latitude; }

    public BigDecimal getLongitude() { return longitude; }

    public Double getAccuracyMeters() { return accuracyMeters; }

    public Double getHeadingDegrees() { return headingDegrees; }

    public Double getSpeedMps() { return speedMps; }

    public Instant getRecordedAt() { return recordedAt; }

    public Instant getUpdatedAt() { return updatedAt; }
}
