package com.swiftdrop.dispatch.dto.response;

import com.swiftdrop.dispatch.entity.enums.VehicleType;

import java.math.BigDecimal;

public class CourierCandidateResponse {

    private String courierId;
    private String courierName;
    /** Always absent in candidate lists (D42); kept for API compatibility. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String courierPhone;
    /** Directory vehicle type, for example MOTORCYCLE or THREE_WHEEL. */
    private String vehicleType;
    private BigDecimal distanceKm;
    private Integer activeDeliveriesCount;
    private Integer maxCapacity;
    private Double matchScore;
    /** D13: why this courier is listed when the distance cannot be computed, e.g. "pickup location unknown: …". */
    private String locationNote;

    public CourierCandidateResponse() {
    }

    public CourierCandidateResponse(String courierId, String courierName, String courierPhone, VehicleType vehicleType,
                                    BigDecimal distanceKm, Integer activeDeliveriesCount, Integer maxCapacity, Double matchScore) {
        this(courierId, courierName, courierPhone, vehicleType == null ? null : vehicleType.name(),
                distanceKm, activeDeliveriesCount, maxCapacity, matchScore);
    }

    public CourierCandidateResponse(String courierId, String courierName, String courierPhone, String vehicleType,
                                    BigDecimal distanceKm, Integer activeDeliveriesCount, Integer maxCapacity, Double matchScore) {
        this.courierId = courierId;
        this.courierName = courierName;
        this.courierPhone = courierPhone;
        this.vehicleType = vehicleType;
        this.distanceKm = distanceKm;
        this.activeDeliveriesCount = activeDeliveriesCount;
        this.maxCapacity = maxCapacity;
        this.matchScore = matchScore;
    }

    public String getCourierId() {
        return courierId;
    }

    public void setCourierId(String courierId) {
        this.courierId = courierId;
    }

    public String getCourierName() {
        return courierName;
    }

    public void setCourierName(String courierName) {
        this.courierName = courierName;
    }

    public String getCourierPhone() {
        return courierPhone;
    }

    public void setCourierPhone(String courierPhone) {
        this.courierPhone = courierPhone;
    }

    public String getVehicleType() {
        return vehicleType;
    }

    public void setVehicleType(String vehicleType) {
        this.vehicleType = vehicleType;
    }

    public BigDecimal getDistanceKm() {
        return distanceKm;
    }

    public void setDistanceKm(BigDecimal distanceKm) {
        this.distanceKm = distanceKm;
    }

    public Integer getActiveDeliveriesCount() {
        return activeDeliveriesCount;
    }

    public void setActiveDeliveriesCount(Integer activeDeliveriesCount) {
        this.activeDeliveriesCount = activeDeliveriesCount;
    }

    public Integer getMaxCapacity() {
        return maxCapacity;
    }

    public void setMaxCapacity(Integer maxCapacity) {
        this.maxCapacity = maxCapacity;
    }

    public Double getMatchScore() {
        return matchScore;
    }

    public void setMatchScore(Double matchScore) {
        this.matchScore = matchScore;
    }

    public String getLocationNote() {
        return locationNote;
    }

    public void setLocationNote(String locationNote) {
        this.locationNote = locationNote;
    }
}
