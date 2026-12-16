package com.chronopulse.server.engine;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Exponential backoff with jitter: base, 2 x base, 4 x base ..., each randomly moved by up to plus or
 * minus {@code jitter}, and never more than the cap. Without the jitter, every task that failed in the
 * same second (because a dependency went down) would retry in the same second too, and keep hammering
 * the recovering dependency in synchronized waves.
 *
 * <p>The jitter is applied before the cap, so the cap really is the longest wait. The lease reaper
 * computes the same formula in SQL ({@code TaskExecutionRepository.requeueExpiredLeases}).
 */
public class BackoffPolicy {

    private final Duration base;
    private final Duration cap;
    private final double jitter;
    private final RandomGenerator random;

    public BackoffPolicy(Duration base, Duration cap, double jitter, RandomGenerator random) {
        if (jitter < 0 || jitter >= 1) {
            throw new IllegalArgumentException("jitter must be in [0, 1), got " + jitter);
        }
        this.base = base;
        this.cap = cap;
        this.jitter = jitter;
        this.random = random;
    }

    /** Delay before the next attempt, given the number of the attempt that just failed (1-based). */
    public Duration delayAfter(int failedAttempt) {
        double exponential = base.toMillis() * Math.pow(2, Math.max(0, failedAttempt - 1));
        double factor = 1 + (random.nextDouble() * 2 - 1) * jitter;
        return Duration.ofMillis(Math.round(Math.min(cap.toMillis(), exponential * factor)));
    }

    public Duration base() {
        return base;
    }

    public Duration cap() {
        return cap;
    }

    public double jitter() {
        return jitter;
    }
}
