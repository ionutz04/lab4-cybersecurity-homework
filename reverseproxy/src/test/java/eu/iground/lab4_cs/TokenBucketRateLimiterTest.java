package eu.iground.lab4_cs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class TokenBucketRateLimiterTest {

    private final AtomicLong now = new AtomicLong();
    // 3 tokens, 1 token back every second.
    private final TokenBucketRateLimiter limiter =
            new TokenBucketRateLimiter(3, 1, Duration.ofSeconds(1), now::get);

    @Test
    void allowsBurstUpToCapacityThenRefuses() {
        assertEquals(2, limiter.tryAcquire("a").remaining());
        assertEquals(1, limiter.tryAcquire("a").remaining());
        assertEquals(0, limiter.tryAcquire("a").remaining());
        TokenBucketRateLimiter.Decision refused = limiter.tryAcquire("a");
        assertFalse(refused.allowed());
        assertEquals(1, refused.retryAfterSeconds());
    }

    @Test
    void refillsOverTimeButNotAboveCapacity() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a");
        }
        now.addAndGet(Duration.ofMillis(1500).toNanos());
        assertTrue(limiter.tryAcquire("a").allowed());
        assertFalse(limiter.tryAcquire("a").allowed(), "only 1.5 tokens came back");

        now.addAndGet(Duration.ofHours(1).toNanos());
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.tryAcquire("a").allowed());
        }
        assertFalse(limiter.tryAcquire("a").allowed(), "bucket never holds more than capacity");
    }

    @Test
    void clientsHaveSeparateBuckets() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("a");
        }
        assertFalse(limiter.tryAcquire("a").allowed());
        assertTrue(limiter.tryAcquire("b").allowed());
    }
}
