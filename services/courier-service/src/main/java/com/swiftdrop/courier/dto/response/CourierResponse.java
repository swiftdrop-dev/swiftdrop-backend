package com.swiftdrop.courier.dto.response;

/**
 * Courier directory entry.
 *
 * <p>{@code id} is the directory key (for example {@code cou_001}). {@code userId} is the courier's
 * Auth Service user id, which is the JWT subject that Parcel and Dispatch use to identify the
 * courier when it acts. Services that store a courier reference must store {@code userId}.
 */
public record CourierResponse(
        String id,
        String name,
        String vehicleType,
        String vehiclePlate,
        Double rating,
        Boolean available,
        Integer deliveriesToday,
        Integer totalDeliveries,
        String userId,
        String phone
) {
    public CourierResponse(String id, String name, String vehicleType, String vehiclePlate, Double rating,
                           Boolean available, Integer deliveriesToday, Integer totalDeliveries) {
        this(id, name, vehicleType, vehiclePlate, rating, available, deliveriesToday, totalDeliveries, null, null);
    }
}
