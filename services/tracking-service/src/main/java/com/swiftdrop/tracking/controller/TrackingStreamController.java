package com.swiftdrop.tracking.controller;

import java.util.Locale;
import java.util.function.Supplier;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.swiftdrop.tracking.exception.UnauthorizedException;
import com.swiftdrop.tracking.realtime.SseHub;
import com.swiftdrop.tracking.security.UserPrincipal;
import com.swiftdrop.tracking.service.LiveTrackingService;


@RestController
@RequestMapping("/api/v1/tracking")
public class TrackingStreamController {

    private final SseHub hub;
    private final LiveTrackingService liveTrackingService;

    public TrackingStreamController(SseHub hub, LiveTrackingService liveTrackingService) {
        this.hub = hub;
        this.liveTrackingService = liveTrackingService;
    }

    @GetMapping(path = "/{trackingNumber}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamForOwner(@PathVariable("trackingNumber") String trackingNumber) {
        UserPrincipal principal = currentPrincipal();
        String userId = principal.getId() != null ? principal.getId().toString() : principal.getEmail();
        String roles = "ROLE_" + principal.getRole().toUpperCase(Locale.ROOT);
        String topic = trackingNumber.trim();

        SseHub.Subscription subscription = hub.open(topic, SseHub.Audience.OWNER, userId, principal.getExpiresAt());
        return activate(subscription, () -> liveTrackingService.ownerSnapshot(topic, userId, roles));
    }

  
    @GetMapping(path = "/public/{trackingNumber}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamForPublic(@PathVariable("trackingNumber") String trackingNumber) {
        String topic = trackingNumber.trim();
        SseHub.Subscription subscription = hub.open(topic, SseHub.Audience.PUBLIC, null, null);
        return activate(subscription, () -> liveTrackingService.publicSnapshot(topic));
    }

   
    private SseEmitter activate(SseHub.Subscription subscription, Supplier<Object> snapshot) {
        try {
            hub.activate(subscription, snapshot.get());
            return subscription.emitter();
        } catch (RuntimeException ex) {
            hub.abandon(subscription);
            throw ex;
        }
    }

    private static UserPrincipal currentPrincipal() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal) {
            return principal;
        }
        throw new UnauthorizedException("Authentication required for live tracking");
    }
}
