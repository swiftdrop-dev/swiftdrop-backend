package com.swiftdrop.tracking.realtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SseHubTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    private MutableClock clock;
    private RecordingHub hub;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        hub = new RecordingHub(clock, 2, 3, 4);
    }

    @AfterEach
    void tearDown() {
        hub.shutdown();
    }

    @Test
    @DisplayName("Snapshot is sent first and deltas published before activation are flushed after it, in order")
    void buffersDeltasUntilSnapshotIsSent() {
        SseHub.Subscription sub = hub.open("TRK-1", SseHub.Audience.OWNER, "user-1", null);

        hub.publish("TRK-1", a -> true, "status", "in_transit");
        hub.publish("TRK-1", a -> true, "location", "6.9,79.8");
        assertThat(hub.events(sub)).isEmpty();

        hub.activate(sub, "full-state");
        hub.publish("TRK-1", a -> true, "status", "out_for_delivery");

        assertThat(hub.events(sub)).containsExactly("snapshot", "status", "location", "status");
    }

    @Test
    @DisplayName("Audience filter keeps owner-only events (location) off public streams")
    void audienceFilterIsApplied() {
        SseHub.Subscription owner = hub.open("TRK-1", SseHub.Audience.OWNER, "user-1", null);
        SseHub.Subscription anonymous = hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null);
        hub.activate(owner, "s");
        hub.activate(anonymous, "s");

        int delivered = hub.publish("TRK-1", a -> a == SseHub.Audience.OWNER, "location", "6.9,79.8");

        assertThat(delivered).isEqualTo(1);
        assertThat(hub.events(owner)).containsExactly("snapshot", "location");
        assertThat(hub.events(anonymous)).containsExactly("snapshot");
    }

    @Test
    @DisplayName("Per-user cap rejects with 429 and frees a slot when a stream is abandoned")
    void perUserCap() {
        SseHub.Subscription first = hub.open("TRK-1", SseHub.Audience.OWNER, "user-1", null);
        hub.open("TRK-2", SseHub.Audience.OWNER, "user-1", null);

        assertThatThrownBy(() -> hub.open("TRK-3", SseHub.Audience.OWNER, "user-1", null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));

        hub.abandon(first);
        hub.open("TRK-3", SseHub.Audience.OWNER, "user-1", null);
        assertThat(hub.activeStreamCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Per-topic and per-instance caps reject with 503")
    void capacityCaps() {
        hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null);
        hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null);
        hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null);
        assertThatThrownBy(() -> hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        hub.open("TRK-2", SseHub.Audience.PUBLIC, null, null);
        assertThatThrownBy(() -> hub.open("TRK-3", SseHub.Audience.PUBLIC, null, null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    @DisplayName("Heartbeat pings live streams and closes streams whose token has expired")
    void heartbeatAndExpiry() {
        SseHub.Subscription expiring = hub.open("TRK-1", SseHub.Audience.OWNER, "user-1", NOW.plusSeconds(60));
        SseHub.Subscription anonymous = hub.open("TRK-1", SseHub.Audience.PUBLIC, null, null);
        hub.activate(expiring, "s");
        hub.activate(anonymous, "s");

        hub.heartbeat();
        assertThat(hub.events(expiring)).containsExactly("snapshot", "ping");

        clock.set(NOW.plusSeconds(61));
        hub.heartbeat();

        assertThat(hub.events(expiring)).containsExactly("snapshot", "ping", "expired");
        assertThat(expiring.isClosed()).isTrue();
        assertThat(anonymous.isClosed()).isFalse();
        assertThat(hub.activeStreamCount()).isEqualTo(1);
        assertThat(hub.publish("TRK-1", a -> true, "status", "x")).isEqualTo(1);
    }

    @Test
    @DisplayName("A failing client connection is removed instead of breaking delivery to others")
    void brokenConnectionIsRemoved() {
        SseHub.Subscription broken = hub.open("TRK-1", SseHub.Audience.OWNER, "user-1", null);
        SseHub.Subscription healthy = hub.open("TRK-1", SseHub.Audience.OWNER, "user-2", null);
        hub.activate(broken, "s");
        hub.activate(healthy, "s");
        hub.emitterOf(broken).failNextSend = true;

        int delivered = hub.publish("TRK-1", a -> true, "status", "x");

        assertThat(delivered).isEqualTo(1);
        assertThat(broken.isClosed()).isTrue();
        assertThat(hub.activeStreamCount()).isEqualTo(1);
    }

    /** Hub whose emitters record the SSE event names they are asked to send. */
    static final class RecordingHub extends SseHub {
        private static final Pattern EVENT_NAME = Pattern.compile("event:([^\\n]+)\\n");
        private final List<RecordingEmitter> emitters = new ArrayList<>();

        RecordingHub(Clock clock, int perUser, int perTopic, int total) {
            super(clock, perUser, perTopic, total, Duration.ofMinutes(30), Duration.ofHours(1));
        }

        @Override
        protected SseEmitter newEmitter(long timeoutMs) {
            RecordingEmitter emitter = new RecordingEmitter(timeoutMs);
            emitters.add(emitter);
            return emitter;
        }

        RecordingEmitter emitterOf(Subscription sub) {
            return (RecordingEmitter) sub.emitter();
        }

        List<String> events(Subscription sub) {
            return emitterOf(sub).names;
        }

        static String nameOf(SseEmitter.SseEventBuilder event) {
            StringBuilder raw = new StringBuilder();
            event.build().forEach(part -> raw.append(part.getData()));
            String text = raw.toString();
            if (text.startsWith(":")) {
                return text.substring(1).trim();
            }
            Matcher matcher = EVENT_NAME.matcher(text);
            return matcher.find() ? matcher.group(1) : "message";
        }
    }

    static final class RecordingEmitter extends SseEmitter {
        final List<String> names = new ArrayList<>();
        boolean failNextSend;

        RecordingEmitter(long timeoutMs) {
            super(timeoutMs);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSend) {
                failNextSend = false;
                throw new IOException("Broken pipe");
            }
            names.add(RecordingHub.nameOf(builder));
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
