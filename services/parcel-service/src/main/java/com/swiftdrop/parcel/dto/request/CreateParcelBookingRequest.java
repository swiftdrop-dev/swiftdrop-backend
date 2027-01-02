package com.swiftdrop.parcel.dto.request;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.swiftdrop.parcel.geo.SriLankaLocation;
import jakarta.validation.constraints.AssertTrue;

public record CreateParcelBookingRequest(
        @NotBlank(message = "Recipient name is required")
        String recipientName,

        @NotBlank(message = "Recipient phone is required")
        @Pattern(regexp = "^(?:0[1-9][0-9]{8}|\\+94[1-9][0-9]{8})$", message = "Recipient phone must be a valid Sri Lankan phone number")
        String recipientPhone,

        @NotBlank(message = "Recipient address is required")
        String recipientAddress,

        @NotBlank(message = "Pickup address is required")
        String pickupAddress,

        String description,

        @NotNull(message = "Weight is required")
        @DecimalMin(value = "0.01", message = "Weight must be at least 0.01 kg")
        BigDecimal weightKg,

        String parcelSize,

        Boolean fragile,

        String paymentMethod,

        BigDecimal totalFee,

        String senderName,

        String senderPhone,

        String fromZoneCode,

        String toZoneCode,

        String deliveryType,

        @NotBlank(message = "Recipient email is required: the delivery code is emailed to the recipient")
        @Email(message = "Recipient email must be a valid email address")
        @Size(max = 254, message = "Recipient email must be at most 254 characters")
        String recipientEmail,

        /* D13: optional map pins. Each pair is given together or not at all, and must lie in Sri Lanka. */
        BigDecimal pickupLatitude,
        BigDecimal pickupLongitude,
        BigDecimal deliveryLatitude,
        BigDecimal deliveryLongitude,

        /* Cash to collect from the recipient; accepted only from merchant-service, which pays it out. */
        @DecimalMin(value = "0.01", message = "codAmount must be greater than zero")
        @Digits(integer = 10, fraction = 2, message = "codAmount must have at most 2 decimal places")
        BigDecimal codAmount
) {
    /** The booking as it was before map pins (no coordinates). */
    public CreateParcelBookingRequest(String recipientName, String recipientPhone, String recipientAddress,
                                      String pickupAddress, String description, BigDecimal weightKg, String parcelSize,
                                      Boolean fragile, String paymentMethod, BigDecimal totalFee, String senderName,
                                      String senderPhone, String fromZoneCode, String toZoneCode, String deliveryType,
                                      String recipientEmail) {
        this(recipientName, recipientPhone, recipientAddress, pickupAddress, description, weightKg, parcelSize, fragile,
                paymentMethod, totalFee, senderName, senderPhone, fromZoneCode, toZoneCode, deliveryType, recipientEmail,
                null, null, null, null, null);
    }

    @JsonIgnore
    @AssertTrue(message = "pickupLatitude and pickupLongitude must be given together and lie in Sri Lanka "
            + "(latitude 5.8 to 10.0, longitude 79.4 to 82.0)")
    public boolean isPickupLocationValid() {
        return SriLankaLocation.isValidPair(pickupLatitude, pickupLongitude);
    }

    @JsonIgnore
    @AssertTrue(message = "deliveryLatitude and deliveryLongitude must be given together and lie in Sri Lanka "
            + "(latitude 5.8 to 10.0, longitude 79.4 to 82.0)")
    public boolean isDeliveryLocationValid() {
        return SriLankaLocation.isValidPair(deliveryLatitude, deliveryLongitude);
    }
}
