package com.swiftdrop.courier.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Courier directory entry.
 *
 * <p>{@code id} is the directory key (for example {@code cou_001}). {@code userId} is the courier's
 * Auth Service user id, which is the JWT subject that Parcel and Dispatch use to identify the
 * courier when it acts. Services that store a courier reference must store {@code userId}.
 *
 * <p>{@code phone} is need-to-know (D42): only a single courier's entry carries it, never the directory list,
 * and it is left out of the JSON when absent.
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
        @JsonInclude(JsonInclude.Include.NON_NULL) String phone
) {
    public CourierResponse(String id, String name, String vehicleType, String vehiclePlate, Double rating,
                           Boolean available, Integer deliveriesToday, Integer totalDeliveries) {
        this(id, name, vehicleType, vehiclePlate, rating, available, deliveriesToday, totalDeliveries, null, null);
    }
}
