package com.asaa.cloud.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-client token buckets: each client may make {@code perMinute} requests in a burst, refilled evenly over a minute.
 * Signed-in callers are keyed by token issuer + subject, anonymous callers by client address, with separate limits.
 *
 * <p>State is in memory, so limits apply per application instance. That is correct for the single-instance control
 * plane of Stages 1-2; a shared store (for example PostgreSQL or a cache) is needed once the API runs as several
 * instances. Memory is bounded: idle buckets are dropped, and if the table is still full a new anonymous client is
 * refused rather than letting a flood of addresses grow memory without limit.</p>
 *
 * <p>Created by {@link SecurityConfig} from the {@code asaa.cloud.rate-limit.*} settings.</p>
 */
public class RateLimiter {

    /** Outcome of one check. {@code retryAfterSeconds} is 0 when allowed. */
    public record Decision(boolean allowed, long limit, long remaining, long retryAfterSeconds) {
    }

    private static final long MINUTE_NANOS = 60_000_000_000L;

    private final boolean enabled;
    private final long authenticatedPerMinute;
    private final long anonymousPerMinute;
    private final int maxClients;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(boolean enabled, long authenticatedPerMinute, long anonymousPerMinute, int maxClients) {
        this(enabled, authenticatedPerMinute, anonymousPerMinute, maxClients, System::nanoTime);
    }

    RateLimiter(boolean enabled, long authenticatedPerMinute, long anonymousPerMinute, int maxClients,
                LongSupplier clock) {
        if (authenticatedPerMinute < 1 || anonymousPerMinute < 1 || maxClients < 1) {
            throw new IllegalArgumentException("rate limits and max-tracked-clients must be at least 1");
        }
        this.enabled = enabled;
        this.authenticatedPerMinute = authenticatedPerMinute;
        this.anonymousPerMinute = anonymousPerMinute;
        this.maxClients = maxClients;
        this.clock = clock;
    }

    public Decision check(String clientKey, boolean authenticated) {
        long limit = authenticated ? authenticatedPerMinute : anonymousPerMinute;
        if (!enabled) {
            return new Decision(true, limit, limit, 0);
        }
        long now = clock.getAsLong();
        String key = (authenticated ? "user:" : "addr:") + clientKey;
        Bucket bucket = buckets.get(key);
        if (bucket == null) {
            if (buckets.size() >= maxClients) {
                dropIdle(now);
                if (buckets.size() >= maxClients && !authenticated) {
                    return new Decision(false, limit, 0, 60);
                }
            }
            bucket = buckets.computeIfAbsent(key, k -> new Bucket(limit, now));
        }
        return bucket.take(now);
    }

    int trackedClients() {
        return buckets.size();
    }

    /** A bucket that has refilled completely carries no state worth keeping. */
    private void dropIdle(long now) {
        buckets.entrySet().removeIf(entry -> entry.getValue().isFull(now));
    }

    private static final class Bucket {
        private final long capacity;
        private double tokens;
        private long updated;

        Bucket(long capacity, long now) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.updated = now;
        }

        synchronized Decision take(long now) {
            refill(now);
            if (tokens >= 1) {
                tokens -= 1;
                return new Decision(true, capacity, (long) Math.floor(tokens), 0);
            }
            double nanosPerToken = (double) MINUTE_NANOS / capacity;
            long waitSeconds = (long) Math.ceil((1 - tokens) * nanosPerToken / 1_000_000_000d);
            return new Decision(false, capacity, 0, Math.max(1, waitSeconds));
        }

        synchronized boolean isFull(long now) {
            refill(now);
            return tokens >= capacity;
        }

        private void refill(long now) {
            long elapsed = now - updated;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + (double) elapsed * capacity / MINUTE_NANOS);
                updated = now;
            }
        }
    }
}
