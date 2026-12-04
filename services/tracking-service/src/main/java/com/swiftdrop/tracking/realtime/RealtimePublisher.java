package com.swiftdrop.tracking.realtime;

import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import com.swiftdrop.tracking.config.RabbitMqConfig;


@Component
public class RealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);

    public static final String DISPATCH_LOCATION_ROUTING_KEY = "tracking.courier.location";

    private final RabbitTemplate rabbitTemplate;

    public RealtimePublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publishLocationAfterCommit(CourierLocationMessage message) {
        AfterCommit.run(() -> send(TrackingRealtimeConfig.LOCATION_ROUTING_KEY, message));
    }

    public void publishStatusAfterCommit(TrackingStatusMessage message) {
        AfterCommit.run(() -> send(TrackingRealtimeConfig.STATUS_ROUTING_KEY, message));
    }

    /**
     * Feeds dispatch-service's courier ranking with the position of a courier who is on an
     * active delivery (the only time a location is recorded at all). Sent as a plain map so
     * the consumer does not need this service's classes.
     */
    public void publishDispatchLocationAfterCommit(String courierId, CourierLocationView location) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("courierId", courierId);
        payload.put("latitude", location.latitude());
        payload.put("longitude", location.longitude());
        payload.put("recordedAt", location.recordedAt().toString());
        AfterCommit.run(() -> send(RabbitMqConfig.EXCHANGE_NAME, DISPATCH_LOCATION_ROUTING_KEY, payload));
    }

    private void send(String routingKey, Object message) {
        send(TrackingRealtimeConfig.REALTIME_EXCHANGE, routingKey, message);
    }

    private void send(String exchange, String routingKey, Object message) {
        try {
            rabbitTemplate.convertAndSend(exchange, routingKey, message);
        } catch (RuntimeException ex) {
            log.warn("Live tracking broadcast failed [{}]: {}", routingKey, ex.getMessage());
        }
    }
}
