package com.asaa.cloud.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000_000L);

    private RateLimiter limiter(long authenticated, long anonymous, int maxClients) {
        return new RateLimiter(true, authenticated, anonymous, maxClients, now::get);
    }

    private void advanceSeconds(double seconds) {
        now.addAndGet((long) (seconds * 1_000_000_000L));
    }

    @Test
    void allowsBurstUpToLimitThenRefusesWithRetryAfter() {
        RateLimiter limiter = limiter(100, 3, 10);
        assertThat(limiter.check("10.0.0.1", false).remaining()).isEqualTo(2);
        assertThat(limiter.check("10.0.0.1", false).allowed()).isTrue();
        assertThat(limiter.check("10.0.0.1", false).allowed()).isTrue();
        RateLimiter.Decision refused = limiter.check("10.0.0.1", false);
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.remaining()).isZero();
        // 3 per minute = one token every 20 seconds.
        assertThat(refused.retryAfterSeconds()).isEqualTo(20);
    }

    @Test
    void refillsEvenlyOverTheMinute() {
        RateLimiter limiter = limiter(100, 3, 10);
        for (int i = 0; i < 3; i++) {
            limiter.check("a", false);
        }
        assertThat(limiter.check("a", false).allowed()).isFalse();
        advanceSeconds(19.9);
        assertThat(limiter.check("a", false).allowed()).isFalse();
        advanceSeconds(0.2);
        assertThat(limiter.check("a", false).allowed()).isTrue();
        assertThat(limiter.check("a", false).allowed()).isFalse();
    }

    @Test
    void clientsAndIdentityKindsHaveSeparateBuckets() {
        RateLimiter limiter = limiter(2, 1, 10);
        assertThat(limiter.check("x", false).allowed()).isTrue();
        assertThat(limiter.check("x", false).allowed()).isFalse();
        // Another address, and a signed-in identity with the same text, are not affected.
        assertThat(limiter.check("y", false).allowed()).isTrue();
        assertThat(limiter.check("x", true).allowed()).isTrue();
        assertThat(limiter.check("x", true).allowed()).isTrue();
        assertThat(limiter.check("x", true).allowed()).isFalse();
    }

    @Test
    void memoryIsBoundedAndIdleClientsAreDropped() {
        RateLimiter limiter = limiter(10, 1, 2);
        limiter.check("a", false);
        limiter.check("b", false);
        // Table full and nobody idle: a new anonymous client is refused instead of growing memory.
        assertThat(limiter.check("c", false).allowed()).isFalse();
        assertThat(limiter.trackedClients()).isEqualTo(2);
        // Signed-in callers are still served even when the table is full of anonymous addresses.
        assertThat(limiter.check("user-1", true).allowed()).isTrue();
        advanceSeconds(61);
        // Everyone refilled, so idle buckets are dropped and the new client gets in.
        assertThat(limiter.check("d", false).allowed()).isTrue();
        assertThat(limiter.trackedClients()).isEqualTo(1);
    }

    @Test
    void disabledAllowsEverything() {
        RateLimiter limiter = new RateLimiter(false, 1, 1, 1, now::get);
        for (int i = 0; i < 5; i++) {
            assertThat(limiter.check("a", false).allowed()).isTrue();
        }
    }

    @Test
    void rejectsNonsenseConfiguration() {
        assertThatThrownBy(() -> limiter(0, 1, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
