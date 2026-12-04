package com.swiftdrop.tracking.realtime;

import org.springframework.amqp.rabbit.annotation.RabbitHandler;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/** Pushes broadcast tracking changes to the streams this instance holds. */
@Component
@RabbitListener(queues = "#{trackingRealtimeQueue.name}",
        containerFactory = TrackingRealtimeConfig.LISTENER_CONTAINER_FACTORY)
public class TrackingRealtimeListener {

    static final String STATUS_EVENT = "status";
    static final String LOCATION_EVENT = "location";

    private final SseHub hub;

    public TrackingRealtimeListener(SseHub hub) {
        this.hub = hub;
    }

    @RabbitHandler
    public void onStatus(TrackingStatusMessage message) {
        hub.publish(message.trackingNumber(), audience -> true, STATUS_EVENT, message);
    }

    /** A courier's position is shown only to the parcel's owner, never on public streams. */
    @RabbitHandler
    public void onLocation(CourierLocationMessage message) {
        for (String trackingNumber : message.trackingNumbers()) {
            hub.publish(trackingNumber, audience -> audience == SseHub.Audience.OWNER, LOCATION_EVENT, message.location());
        }
    }
}
