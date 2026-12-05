package com.swiftdrop.parcel.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;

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

        @jakarta.validation.constraints.NotBlank(message = "Recipient email is required: the delivery code is emailed to the recipient")
        @Email(message = "Recipient email must be a valid email address")
        @Size(max = 254, message = "Recipient email must be at most 254 characters")
        String recipientEmail
) {
}
