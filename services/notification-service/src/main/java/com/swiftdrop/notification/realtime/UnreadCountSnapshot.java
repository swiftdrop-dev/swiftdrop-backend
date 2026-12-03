package com.swiftdrop.notification.realtime;

// Payload of the initial {@code snapshot} event on a user's stream
public record UnreadCountSnapshot(long unreadCount) {
}
