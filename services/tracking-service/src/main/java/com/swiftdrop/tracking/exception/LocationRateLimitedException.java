package com.swiftdrop.tracking.exception;

/** A courier sent location fixes faster than the minimum interval. Mapped to 429 with Retry-After. */
public class LocationRateLimitedException extends RuntimeException {

    private final long retryAfterSeconds;

    public LocationRateLimitedException(long retryAfterSeconds) {
        super("Location updates are too frequent; retry in " + retryAfterSeconds + "s");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
