package com.swiftdrop.tracking.realtime;

import java.time.Instant;

/** A courier's position as shown to the owner of a parcel they are carrying. */
public record CourierLocationView(
        double latitude,
        double longitude,
        Double accuracyMeters,
        Double headingDegrees,
        Double speedMps,
        Instant recordedAt
) {
}
