package com.swiftdrop.gateway.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * D25: decides whether a signature-valid token is still good: the account exists and is active, and the token's
 * version is not older than the account's. Answers are cached per user for {@code ttl} (30 s), so a revocation takes
 * effect within that window. When auth-service cannot answer, a cached answer is used for up to {@code staleFor}
 * (5 min) past its ttl; with none, the result is UNAVAILABLE and the request is refused, never let through unchecked.
 * A token newer than the cached version makes the gateway read the state again at once.
 */
public final class TokenRevocationCheck {

    public enum Decision { ALLOW, REVOKED, UNAVAILABLE }

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationCheck.class);

    private record Entry(Optional<TokenState> state, Instant fetchedAt) {
    }

    private final TokenStateSource source;
    private final Clock clock;
    private final Duration ttl;
    private final Duration staleFor;
    private final int maxEntries;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public TokenRevocationCheck(TokenStateSource source, Clock clock, Duration ttl, Duration staleFor, int maxEntries) {
        this.source = source;
        this.clock = clock;
        this.ttl = ttl;
        this.staleFor = staleFor;
        this.maxEntries = maxEntries;
    }

    public Decision check(String userId, int tokenVersion) {
        Instant now = clock.instant();
        Entry cached = cache.get(userId);
        if (cached != null && cached.fetchedAt().plus(ttl).isAfter(now) && !newerThan(cached, tokenVersion)) {
            return decide(cached.state(), tokenVersion);
        }
        try {
            Entry fresh = new Entry(source.fetch(userId), now);
            if (cache.size() >= maxEntries) {
                evict(now);
            }
            cache.put(userId, fresh);
            return decide(fresh.state(), tokenVersion);
        } catch (TokenStateUnavailableException e) {
            if (cached != null && cached.fetchedAt().plus(ttl).plus(staleFor).isAfter(now)) {
                log.warn("auth-service token check unavailable ({}); using a cached answer", e.getMessage());
                return decide(cached.state(), tokenVersion);
            }
            log.warn("auth-service token check unavailable ({}); refusing the request", e.getMessage());
            return Decision.UNAVAILABLE;
        }
    }

    /**
     * A token newer than the cached version was issued after the cached answer (for example on signing in after a
     * reactivation), so the answer is out of date. Only auth-service can sign such a token, so this cannot be used
     * to make the gateway call auth-service at will.
     */
    private static boolean newerThan(Entry cached, int tokenVersion) {
        return cached.state().map(s -> tokenVersion > s.tokenVersion()).orElse(false);
    }

    private static Decision decide(Optional<TokenState> state, int tokenVersion) {
        return state.filter(TokenState::active).filter(s -> tokenVersion >= s.tokenVersion()).isPresent()
                ? Decision.ALLOW : Decision.REVOKED;
    }

    /** Drops entries too old to use even as a fallback; if that frees nothing, starts over. */
    private void evict(Instant now) {
        cache.entrySet().removeIf(e -> !e.getValue().fetchedAt().plus(ttl).plus(staleFor).isAfter(now));
        if (cache.size() >= maxEntries) {
            cache.clear();
        }
    }

    int size() {
        return cache.size();
    }
}
