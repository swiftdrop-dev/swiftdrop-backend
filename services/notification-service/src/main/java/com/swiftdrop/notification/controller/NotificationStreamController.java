package com.swiftdrop.notification.controller;

import com.swiftdrop.notification.exception.UnauthorizedException;
import com.swiftdrop.notification.realtime.SseHub;
import com.swiftdrop.notification.realtime.UnreadCountSnapshot;
import com.swiftdrop.notification.security.UserPrincipal;
import com.swiftdrop.notification.service.NotificationService;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Live stream of the caller's own notifications: a {@code snapshot} with the unread count, then one
 * {@code notification} event per new notification (with the updated unread count).
 */
@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationStreamController {

    private final SseHub hub;
    private final NotificationService notificationService;

    public NotificationStreamController(SseHub hub, NotificationService notificationService) {
        this.hub = hub;
        this.notificationService = notificationService;
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            throw new UnauthorizedException("Authentication required for live notifications");
        }
        // Same identity resolution as NotificationController, so streams match stored recipient ids.
        String userId = principal.getId() != null ? principal.getId().toString() : principal.getEmail();

        SseHub.Subscription subscription = hub.open(userId, SseHub.Audience.OWNER, userId, principal.getExpiresAt());
        try {
            hub.activate(subscription, new UnreadCountSnapshot(notificationService.getUnreadCount(userId)));
            return subscription.emitter();
        } catch (RuntimeException ex) {
            hub.abandon(subscription);
            throw ex;
        }
    }
}
