package com.swiftdrop.parcel.dto.request;

import java.math.BigDecimal;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record DeliveryCompletionRequest(
        @NotNull(message = "challengeId is required")
        UUID challengeId,

        @NotNull(message = "photoProofId is required")
        UUID photoProofId,

        /** The cash the courier took from the recipient; required when the parcel has a codAmount. */
        BigDecimal codCollectedAmount
) {
}
