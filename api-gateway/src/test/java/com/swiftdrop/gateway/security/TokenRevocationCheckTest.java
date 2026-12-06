package com.swiftdrop.gateway.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.swiftdrop.gateway.security.TokenRevocationCheck.Decision.ALLOW;
import static com.swiftdrop.gateway.security.TokenRevocationCheck.Decision.REVOKED;
import static com.swiftdrop.gateway.security.TokenRevocationCheck.Decision.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;

/** D25: the gateway's cached token check. */
class TokenRevocationCheckTest {

    private final MutableClock clock = new MutableClock();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<Object> answer = new AtomicReference<>(new TokenState(true, 0));

    private final TokenStateSource source = id -> {
        calls.incrementAndGet();
        Object a = answer.get();
        if (a instanceof RuntimeException e) throw e;
        return Optional.ofNullable((TokenState) a);
    };

    private final TokenRevocationCheck check = new TokenRevocationCheck(source, clock, Duration.ofSeconds(30), Duration.ofMinutes(5), 3);

    @Test
    void answersAreCachedForTheTtl() {
        assertThat(check.check("u1", 0)).isEqualTo(ALLOW);
        clock.advance(Duration.ofSeconds(29));
        assertThat(check.check("u1", 0)).isEqualTo(ALLOW);
        assertThat(calls).hasValue(1);
        clock.advance(Duration.ofSeconds(2));
        check.check("u1", 0);
        assertThat(calls).hasValue(2);
    }

    @Test
    void aDeactivatedUserLosesAccessWithinTheCacheWindow() {
        assertThat(check.check("u1", 0)).isEqualTo(ALLOW);
        answer.set(new TokenState(false, 1)); // admin deactivates the account
        clock.advance(Duration.ofSeconds(31));
        assertThat(check.check("u1", 0)).isEqualTo(REVOKED);
    }

    @Test
    void aDemotedUsersOldTokenIsRefusedButTheNewOneIsAccepted() {
        assertThat(check.check("u1", 0)).isEqualTo(ALLOW);
        answer.set(new TokenState(true, 1)); // role changed
        clock.advance(Duration.ofSeconds(31));
        assertThat(check.check("u1", 0)).isEqualTo(REVOKED);
        assertThat(check.check("u1", 1)).isEqualTo(ALLOW);
        assertThat(check.check("u1", 2)).isEqualTo(ALLOW);
    }

    @Test
    void aTokenIssuedAfterReactivationIsAcceptedAtOnceNotAfterTheCacheWindow() {
        answer.set(new TokenState(false, 1)); // deactivated
        assertThat(check.check("u1", 0)).isEqualTo(REVOKED);
        answer.set(new TokenState(true, 2)); // reactivated; the user signs in and gets a version-2 token
        clock.advance(Duration.ofSeconds(5));
        assertThat(check.check("u1", 2)).isEqualTo(ALLOW);
        assertThat(check.check("u1", 1)).as("tokens from before the deactivation stay refused").isEqualTo(REVOKED);
        assertThat(calls).hasValue(2);
    }

    @Test
    void tokensNoNewerThanTheCacheDoNotTriggerLookups() {
        answer.set(new TokenState(false, 1));
        for (int i = 0; i < 5; i++) assertThat(check.check("u1", 1)).isEqualTo(REVOKED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void anUnknownAccountIsRevoked() {
        answer.set(null);
        assertThat(check.check("ghost", 0)).isEqualTo(REVOKED);
    }

    @Test
    void whileAuthIsDownACachedAnswerIsUsedForFiveMinutesThenRequestsAreRefused() {
        assertThat(check.check("u1", 0)).isEqualTo(ALLOW);
        answer.set(new TokenStateUnavailableException("down"));
        clock.advance(Duration.ofMinutes(5));
        assertThat(check.check("u1", 0)).as("within ttl + 5 min").isEqualTo(ALLOW);
        clock.advance(Duration.ofSeconds(31));
        assertThat(check.check("u1", 0)).isEqualTo(UNAVAILABLE);
        assertThat(check.check("never-seen", 0)).as("no cached answer").isEqualTo(UNAVAILABLE);
    }

    @Test
    void aRevokedAnswerStaysRevokedWhileAuthIsDown() {
        answer.set(new TokenState(false, 1));
        assertThat(check.check("u1", 0)).isEqualTo(REVOKED);
        answer.set(new TokenStateUnavailableException("down"));
        clock.advance(Duration.ofMinutes(1));
        assertThat(check.check("u1", 0)).isEqualTo(REVOKED);
    }

    @Test
    void theCacheIsBounded() {
        for (int i = 0; i < 10; i++) check.check("u" + i, 0);
        assertThat(check.size()).isLessThanOrEqualTo(3);
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-06T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
