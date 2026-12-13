package io.github.softdev179.llmgateway.core;

import java.util.function.LongSupplier;

/**
 * Token-bucket rate limiter: the bucket holds up to {@code capacity} tokens and refills
 * continuously at {@code refillPerSecond}. Each request takes one token; an empty bucket
 * means 429. Unlike a fixed one-minute window, it allows short bursts up to the capacity
 * but no sustained rate above the refill rate, and there's no burst at window boundaries.
 */
public final class TokenBucket {

    private final double capacity;
    private final double refillPerNano;
    private final LongSupplier clockNanos;
    private double tokens;
    private long lastRefill;

    public TokenBucket(int capacity, double refillPerSecond, LongSupplier clockNanos) {
        if (capacity < 1 || refillPerSecond <= 0) throw new IllegalArgumentException("capacity >= 1 and refill > 0");
        this.capacity = capacity;
        this.refillPerNano = refillPerSecond / 1_000_000_000d;
        this.clockNanos = clockNanos;
        this.tokens = capacity;
        this.lastRefill = clockNanos.getAsLong();
    }

    /** A bucket allowing {@code perMinute} requests per minute, with bursts up to that many. */
    public static TokenBucket perMinute(int perMinute, LongSupplier clockNanos) {
        return new TokenBucket(perMinute, perMinute / 60.0, clockNanos);
    }

    public synchronized boolean tryAcquire() {
        refill();
        if (tokens >= 1.0) {
            tokens -= 1.0;
            return true;
        }
        return false;
    }

    /** Whole seconds until one token is available (for the Retry-After header). */
    public synchronized int secondsUntilAvailable() {
        refill();
        if (tokens >= 1.0) return 0;
        double nanos = (1.0 - tokens) / refillPerNano;
        return (int) Math.ceil(nanos / 1_000_000_000d);
    }

    private void refill() {
        long now = clockNanos.getAsLong();
        tokens = Math.min(capacity, tokens + (now - lastRefill) * refillPerNano);
        lastRefill = now;
    }
}
