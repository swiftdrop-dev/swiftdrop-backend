package com.swiftdrop.tracking.dto.response;

import com.swiftdrop.tracking.realtime.CourierLocationView;

// Initial event of an owner tracking stream: the tracking view plus the courier's position when shared
public record LiveTrackingSnapshot(
        CustomerTrackingResponse tracking,
        boolean locationSharingActive,
        CourierLocationView courierLocation
) {
}
