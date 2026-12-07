package com.swiftdrop.parcel.dto.response;

import java.time.Instant;

public record ParcelFeedbackResponse(
        String parcelId,
        String trackingNumber,
        int rating,
        String comment,
        Instant submittedAt
) {
}
