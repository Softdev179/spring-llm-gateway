package io.github.softdev179.llmgateway.core;

import java.util.function.LongSupplier;

/**
 * Stops sending traffic to a provider that keeps failing, so requests fail over to the next
 * provider immediately instead of each waiting for a timeout.
 *
 * <pre>
 *   CLOSED  --(N consecutive failures)-->  OPEN
 *   OPEN    --(cool-down elapsed)------->  HALF_OPEN   (one trial request allowed)
 *   HALF_OPEN --(trial succeeds)-------->  CLOSED
 *   HALF_OPEN --(trial fails)----------->  OPEN        (cool-down starts again)
 * </pre>
 *
 * The same idea as Resilience4j's CircuitBreaker, written out (about 60 lines) so every
 * transition is visible and unit-testable with a fake clock.
 */
public final class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long openMillis;
    private final LongSupplier clockMillis;

    private State state = State.CLOSED;
    private int consecutiveFailures;
    private long openedAt;
    private boolean trialInFlight;

    public CircuitBreaker(int failureThreshold, long openMillis, LongSupplier clockMillis) {
        if (failureThreshold < 1) throw new IllegalArgumentException("failureThreshold must be >= 1");
        this.failureThreshold = failureThreshold;
        this.openMillis = openMillis;
        this.clockMillis = clockMillis;
    }

    /** True if a request may be sent now. In HALF_OPEN only one trial request is let through. */
    public synchronized boolean tryAcquire() {
        if (state == State.OPEN && clockMillis.getAsLong() - openedAt >= openMillis) {
            state = State.HALF_OPEN;
            trialInFlight = false;
        }
        switch (state) {
            case CLOSED:
                return true;
            case HALF_OPEN:
                if (trialInFlight) return false;
                trialInFlight = true;
                return true;
            default:
                return false;
        }
    }

    public synchronized void onSuccess() {
        state = State.CLOSED;
        consecutiveFailures = 0;
        trialInFlight = false;
    }

    public synchronized void onFailure() {
        consecutiveFailures++;
        if (state == State.HALF_OPEN || consecutiveFailures >= failureThreshold) {
            state = State.OPEN;
            openedAt = clockMillis.getAsLong();
            trialInFlight = false;
        }
    }

    public synchronized State state() {
        // Report HALF_OPEN once the cool-down has passed, even before the next request arrives.
        if (state == State.OPEN && clockMillis.getAsLong() - openedAt >= openMillis) return State.HALF_OPEN;
        return state;
    }
}
