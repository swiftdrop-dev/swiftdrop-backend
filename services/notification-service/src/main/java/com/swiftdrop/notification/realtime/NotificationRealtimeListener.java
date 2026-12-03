package com.swiftdrop.notification.realtime;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;


@Component
public class NotificationRealtimeListener {

    static final String NOTIFICATION_EVENT = "notification";

    private final SseHub hub;

    public NotificationRealtimeListener(SseHub hub) {
        this.hub = hub;
    }

    @RabbitListener(queues = "#{notificationRealtimeQueue.name}",
            containerFactory = NotificationRealtimeConfig.LISTENER_CONTAINER_FACTORY)
    public void onNotificationCreated(NotificationCreatedMessage message) {
        hub.publish(message.recipientId(), audience -> true, NOTIFICATION_EVENT,
                new NotificationStreamEvent(message.notification(), message.unreadCount()));
    }
}
