package com.swiftdrop.parcel.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;

public record CreateParcelBookingRequest(
        @NotBlank(message = "Recipient name is required")
        String recipientName,

        @NotBlank(message = "Recipient phone is required")
        @Pattern(regexp = "^0[0-9]{9}$", message = "Recipient phone must be a 10-digit Sri Lankan number starting with 0")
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

        String deliveryType
) {
}
