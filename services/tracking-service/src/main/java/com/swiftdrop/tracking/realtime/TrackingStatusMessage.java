package com.swiftdrop.tracking.realtime;

import java.time.Instant;

import com.swiftdrop.tracking.dto.response.TrackingTimelineItemDto;


public record TrackingStatusMessage(
        String trackingNumber,
        String status,
        Instant statusUpdatedAt,
        TrackingTimelineItemDto item
) {
}
