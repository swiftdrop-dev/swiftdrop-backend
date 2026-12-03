package com.swiftdrop.dispatch.client;

/**
 * Courier directory entry as Dispatch needs it.
 *
 * <p>{@code id} is the directory key (for example {@code cou_001}); {@code userId} is the courier's
 * Auth user id. Dispatch stores and publishes {@code userId}, because Parcel authorizes courier
 * actions (assigned deliveries, OTP, proof, completion) against the JWT subject.
 */
public record CourierSnapshot(
        String id,
        Boolean available,
        String userId,
        String name,
        String phone,
        String vehicleType,
        Double rating) {

    public CourierSnapshot(String id, Boolean available) {
        this(id, available, null, null, null, null, null);
    }

    /** True when {@code requested} names this courier by directory id or by user id. */
    public boolean matches(String requested) {
        return requested != null && (requested.equals(id) || requested.equals(userId));
    }

    public boolean isLinkedToUser() {
        return userId != null && !userId.isBlank();
    }
}
