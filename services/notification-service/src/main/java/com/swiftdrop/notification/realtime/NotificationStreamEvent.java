package com.swiftdrop.notification.realtime;

import com.swiftdrop.notification.dto.response.NotificationResponse;

// Payload of the {@code notification} event on a user's stream
public record NotificationStreamEvent(NotificationResponse notification, long unreadCount) {
}
