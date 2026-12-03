package com.swiftdrop.notification.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import com.swiftdrop.notification.entity.Notification;
import com.swiftdrop.notification.service.NotificationService;


@Component
public class NotificationRealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(NotificationRealtimePublisher.class);
    static final String ANONYMOUS_RECIPIENT = "cust_anonymous";

    private final RabbitTemplate rabbitTemplate;
    private final NotificationService notificationService;

    public NotificationRealtimePublisher(RabbitTemplate rabbitTemplate, NotificationService notificationService) {
        this.rabbitTemplate = rabbitTemplate;
        this.notificationService = notificationService;
    }

    public void publishAfterCommit(Notification notification) {
        String recipientId = notification.getRecipientId();
        if (recipientId == null || recipientId.isBlank() || ANONYMOUS_RECIPIENT.equals(recipientId)) {
            return;
        }
        AfterCommit.run(() -> {
            try {
                long unread = notificationService.getUnreadCount(recipientId);
                NotificationCreatedMessage message = new NotificationCreatedMessage(
                        recipientId, notificationService.toResponseDto(notification), unread);
                rabbitTemplate.convertAndSend(NotificationRealtimeConfig.REALTIME_EXCHANGE,
                        NotificationRealtimeConfig.NOTIFICATION_CREATED_ROUTING_KEY, message);
            } catch (RuntimeException ex) {
                log.warn("Live notification broadcast failed [notification={}]: {}", notification.getId(), ex.getMessage());
            }
        });
    }
}
