package com.swiftdrop.tracking.dto.request;

import java.time.Instant;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;


public record CourierLocationUpdateRequest(
        @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
        @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
        @DecimalMin("0.0") @DecimalMax("10000.0") Double accuracyMeters,
        @DecimalMin("0.0") @DecimalMax(value = "360.0", inclusive = false) Double headingDegrees,
        @DecimalMin("0.0") @DecimalMax("100.0") Double speedMps,
        @NotNull Instant recordedAt
) {
}
