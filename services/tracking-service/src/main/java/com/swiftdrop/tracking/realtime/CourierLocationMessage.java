package com.swiftdrop.tracking.realtime;

import java.util.List;

/** Broadcast between instances: a new courier position for every parcel that courier is carrying. */
public record CourierLocationMessage(
        List<String> trackingNumbers,
        CourierLocationView location
) {
}
