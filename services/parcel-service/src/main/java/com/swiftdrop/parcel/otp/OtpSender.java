package com.swiftdrop.parcel.otp;

/**
 * Delivers a delivery OTP to the parcel's email destination. Exactly one implementation is active, chosen by
 * {@code parcel.otp.sender}: {@code smtp} (local and E2E, e.g. Mailpit) or {@code ses} (AWS). With none,
 * issuing an OTP fails with 503 and no challenge is kept. Implementations must never log or persist the code.
 */
public interface OtpSender {
    void sendOtp(OtpDeliveryCommand command);
}
