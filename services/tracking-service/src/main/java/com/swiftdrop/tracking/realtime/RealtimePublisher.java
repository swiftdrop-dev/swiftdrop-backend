package com.swiftdrop.tracking.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Announces tracking changes to every instance once the transaction that recorded them commits.
 * Best effort: a failed broadcast is logged, never allowed to fail the write that caused it.
 */
@Component
public class RealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(RealtimePublisher.class);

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

    private void send(String routingKey, Object message) {
        try {
            rabbitTemplate.convertAndSend(TrackingRealtimeConfig.REALTIME_EXCHANGE, routingKey, message);
        } catch (RuntimeException ex) {
            log.warn("Live tracking broadcast failed [{}]: {}", routingKey, ex.getMessage());
        }
    }
}
