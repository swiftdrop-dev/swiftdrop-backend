package com.swiftdrop.parcel.otp;

import java.time.Duration;
import java.time.Instant;

/** Subject and body of the delivery-code email. Built in memory only; never logged. */
final class OtpEmail {
    private OtpEmail() {
    }

    static String subject(OtpDeliveryCommand command) {
        return "Your SwiftDrop delivery code for " + command.trackingNumber();
    }

    static String body(OtpDeliveryCommand command, Instant now) {
        long minutes = Math.max(1, Duration.between(now, command.expiresAt()).toMinutes());
        return "Your SwiftDrop parcel " + command.trackingNumber() + " is out for delivery.\n\n"
                + "Delivery code: " + new String(command.otpCode()) + "\n\n"
                + "Give this code to the courier only when you receive the parcel. "
                + "It expires in " + minutes + " minutes.\n\n"
                + "If you did not expect this parcel, ignore this email. SwiftDrop staff will never ask you for this code.";
    }
}
