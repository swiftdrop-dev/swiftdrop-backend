package com.swiftdrop.notification.realtime;

import com.swiftdrop.notification.dto.response.NotificationResponse;

// Broadcast to every notification-service instance after a notification is committed
public record NotificationCreatedMessage(
        String recipientId,
        NotificationResponse notification,
        long unreadCount
) {
}
