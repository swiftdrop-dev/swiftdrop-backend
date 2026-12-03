package com.swiftdrop.notification.realtime;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PreDestroy;


@Component
public class SseHub {

    public enum Audience { OWNER, PUBLIC }

    private static final Logger log = LoggerFactory.getLogger(SseHub.class);
    static final String SNAPSHOT_EVENT = "snapshot";
    static final String EXPIRED_EVENT = "expired";
    private static final long CLIENT_RETRY_MS = 3_000;

    private final Clock clock;
    private final int maxPerUser;
    private final int maxPerTopic;
    private final int maxTotal;
    private final Duration timeout;
    private final ScheduledExecutorService heartbeatScheduler;

    private final Map<String, Set<Subscription>> byTopic = new ConcurrentHashMap<>();
    private final Map<String, Integer> perUser = new ConcurrentHashMap<>();
    private int total;

    public SseHub(Clock clock,
                  @Value("${realtime.sse.max-streams-per-user:5}") int maxPerUser,
                  @Value("${realtime.sse.max-streams-per-topic:200}") int maxPerTopic,
                  @Value("${realtime.sse.max-streams-total:2000}") int maxTotal,
                  @Value("${realtime.sse.timeout:30m}") Duration timeout,
                  @Value("${realtime.sse.heartbeat-interval:20s}") Duration heartbeatInterval) {
        this.clock = clock;
        this.maxPerUser = maxPerUser;
        this.maxPerTopic = maxPerTopic;
        this.maxTotal = maxTotal;
        this.timeout = timeout;
        this.heartbeatScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        long periodMs = heartbeatInterval.toMillis();
        heartbeatScheduler.scheduleAtFixedRate(this::heartbeat, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Registers a new stream. Throws 429 when the user already has too many streams open and 503 when
     * the topic or the instance is at capacity.
     *
     * @param userKey   identity used for the per-user cap, or {@code null} for anonymous streams
     * @param expiresAt instant the stream must close (token expiry), or {@code null}
     */
    public synchronized Subscription open(String topic, Audience audience, String userKey, Instant expiresAt) {
        if (total >= maxTotal) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Live update capacity reached, retry later");
        }
        if (userKey != null && perUser.getOrDefault(userKey, 0) >= maxPerUser) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many live update streams open");
        }
        Set<Subscription> topicSubs = byTopic.computeIfAbsent(topic, key -> ConcurrentHashMap.newKeySet());
        if (topicSubs.size() >= maxPerTopic) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Too many viewers for this parcel, retry later");
        }

        SseEmitter emitter = newEmitter(timeout.toMillis());
        Subscription subscription = new Subscription(topic, audience, userKey, expiresAt, emitter);
        topicSubs.add(subscription);
        if (userKey != null) {
            perUser.merge(userKey, 1, Integer::sum);
        }
        total++;

        emitter.onCompletion(() -> remove(subscription));
        emitter.onTimeout(() -> close(subscription));
        emitter.onError(error -> remove(subscription));
        return subscription;
    }

    
    public void activate(Subscription subscription, Object snapshot) {
        synchronized (subscription) {
            if (subscription.closed) {
                return;
            }
            if (!send(subscription, SseEmitter.event().name(SNAPSHOT_EVENT).reconnectTime(CLIENT_RETRY_MS).data(snapshot))) {
                return;
            }
            subscription.ready = true;
            while (!subscription.pending.isEmpty()) {
                if (!send(subscription, subscription.pending.poll())) {
                    return;
                }
            }
        }
    }

    
    public void abandon(Subscription subscription) {
        remove(subscription);
    }

 
    public int publish(String topic, Predicate<Audience> audienceFilter, String eventName, Object data) {
        Set<Subscription> topicSubs = byTopic.get(topic);
        if (topicSubs == null || topicSubs.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (Subscription subscription : topicSubs) {
            if (!audienceFilter.test(subscription.audience)) {
                continue;
            }
            synchronized (subscription) {
                if (subscription.closed) {
                    continue;
                }
                SseEmitter.SseEventBuilder event = SseEmitter.event().name(eventName).data(data);
                if (!subscription.ready) {
                    subscription.pending.add(event);
                    delivered++;
                } else if (send(subscription, event)) {
                    delivered++;
                }
            }
        }
        return delivered;
    }

    public synchronized int activeStreamCount() {
        return total;
    }

    void heartbeat() {
        Instant now = clock.instant();
        List<Subscription> all = new ArrayList<>();
        byTopic.values().forEach(all::addAll);
        for (Subscription subscription : all) {
            synchronized (subscription) {
                if (subscription.closed) {
                    continue;
                }
                if (subscription.expiresAt != null && !now.isBefore(subscription.expiresAt)) {
                    // Tell the client why, so it reconnects with a fresh token instead of backing off
                    send(subscription, SseEmitter.event().name(EXPIRED_EVENT).data("token-expired"));
                    close(subscription);
                } else if (subscription.ready) {
                    send(subscription, SseEmitter.event().comment("ping"));
                }
            }
        }
    }

    @PreDestroy
    void shutdown() {
        heartbeatScheduler.shutdownNow();
        List<Subscription> all = new ArrayList<>();
        byTopic.values().forEach(all::addAll);
        all.forEach(this::close);
    }

    protected SseEmitter newEmitter(long timeoutMs) {
        return new SseEmitter(timeoutMs);
    }

    private boolean send(Subscription subscription, SseEmitter.SseEventBuilder event) {
        try {
            subscription.emitter.send(event);
            return true;
        } catch (IOException | IllegalStateException ex) {
            // Client went away; the container will also report it, removal is idempotent
            log.debug("Dropping live stream [topic={}]: {}", subscription.topic, ex.getMessage());
            remove(subscription);
            return false;
        }
    }

    private void close(Subscription subscription) {
        remove(subscription);
        try {
            subscription.emitter.complete();
        } catch (RuntimeException ignored) {
            // Already completed by the container.
        }
    }

    private synchronized void remove(Subscription subscription) {
        if (subscription.closed) {
            return;
        }
        subscription.closed = true;
        subscription.pending.clear();
        Set<Subscription> topicSubs = byTopic.get(subscription.topic);
        if (topicSubs != null) {
            topicSubs.remove(subscription);
            if (topicSubs.isEmpty()) {
                byTopic.remove(subscription.topic, topicSubs);
            }
        }
        if (subscription.userKey != null) {
            perUser.computeIfPresent(subscription.userKey, (key, count) -> count <= 1 ? null : count - 1);
        }
        total--;
    }

   
    public static final class Subscription {
        private final String topic;
        private final Audience audience;
        private final String userKey;
        private final Instant expiresAt;
        private final SseEmitter emitter;
        private final Deque<SseEmitter.SseEventBuilder> pending = new ArrayDeque<>();
        private boolean ready;
        private volatile boolean closed;

        private Subscription(String topic, Audience audience, String userKey, Instant expiresAt, SseEmitter emitter) {
            this.topic = topic;
            this.audience = audience;
            this.userKey = userKey;
            this.expiresAt = expiresAt;
            this.emitter = emitter;
        }

        public SseEmitter emitter() {
            return emitter;
        }

        public boolean isClosed() {
            return closed;
        }
    }
}
