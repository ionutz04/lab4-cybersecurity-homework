package eu.iground.lab4_cs;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Token bucket rate limiter, one bucket per client key.
 *
 * <p>Each bucket holds at most {@code capacity} tokens and starts full. A request takes one
 * token; tokens come back at {@code refillTokens} per {@code refillPeriod}, added
 * continuously rather than in steps. A request that finds the bucket empty is refused, and
 * the caller learns how long until the next token arrives.
 */
public class TokenBucketRateLimiter {

    /** Above this many tracked clients, buckets that have refilled completely are dropped. */
    private static final int CLEANUP_THRESHOLD = 10_000;

    public record Decision(boolean allowed, long remaining, long retryAfterSeconds) {
    }

    private final long capacity;
    private final double tokensPerNano;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(long capacity, long refillTokens, Duration refillPeriod) {
        this(capacity, refillTokens, refillPeriod, System::nanoTime);
    }

    TokenBucketRateLimiter(long capacity, long refillTokens, Duration refillPeriod, LongSupplier clock) {
        if (capacity < 1 || refillTokens < 1 || refillPeriod.isZero() || refillPeriod.isNegative()) {
            throw new IllegalArgumentException(
                    "rate-limit: capacity and refill-tokens must be >= 1 and refill-period > 0");
        }
        this.capacity = capacity;
        this.tokensPerNano = (double) refillTokens / refillPeriod.toNanos();
        this.clock = clock;
    }

    public long capacity() {
        return capacity;
    }

    public Decision tryAcquire(String clientKey) {
        if (buckets.size() > CLEANUP_THRESHOLD) {
            long now = clock.getAsLong();
            buckets.values().removeIf(b -> b.isFull(now));
        }
        return buckets.computeIfAbsent(clientKey, k -> new Bucket(clock.getAsLong())).tryAcquire();
    }

    private final class Bucket {
        private double tokens = capacity;
        private long lastRefill;

        Bucket(long now) {
            this.lastRefill = now;
        }

        synchronized Decision tryAcquire() {
            refill(clock.getAsLong());
            if (tokens >= 1) {
                tokens -= 1;
                return new Decision(true, (long) Math.floor(tokens), 0);
            }
            double nanosUntilToken = (1 - tokens) / tokensPerNano;
            long retryAfter = Math.max(1, (long) Math.ceil(nanosUntilToken / 1_000_000_000d));
            return new Decision(false, 0, retryAfter);
        }

        synchronized boolean isFull(long now) {
            refill(now);
            return tokens >= capacity;
        }

        private void refill(long now) {
            long elapsed = now - lastRefill;
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * tokensPerNano);
                lastRefill = now;
            }
        }
    }
}
