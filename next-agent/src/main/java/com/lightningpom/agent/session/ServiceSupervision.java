package com.lightningpom.agent.session;

import java.util.Objects;

/**
 * The supervisor's restart timing (M14-2). The production ladder and window are the values ROADMAP §6 / M14
 * decision 3 and 4 pinned: back off 1s/5s/30s/2m/10m between failure restarts, and a sliding 10-minute window in
 * which 5 crashes stop the service in {@code FAILED}. They live in one record so a test can witness the mechanism
 * with scaled constants while a separate assertion pins these production numbers.
 */
record ServiceSupervision(long[] backoffMillis, long crashWindowMillis, int crashThreshold) {

    static final ServiceSupervision DEFAULT =
            new ServiceSupervision(new long[] {1_000, 5_000, 30_000, 120_000, 600_000}, 600_000, 5);

    ServiceSupervision {
        Objects.requireNonNull(backoffMillis, "backoffMillis");
        if (backoffMillis.length == 0) {
            throw new IllegalArgumentException("the backoff ladder needs at least one rung");
        }
        for (long rung : backoffMillis) {
            if (rung < 0) {
                throw new IllegalArgumentException("backoff rungs cannot be negative");
            }
        }
        if (crashWindowMillis <= 0) {
            throw new IllegalArgumentException("crashWindowMillis must be positive");
        }
        if (crashThreshold < 1) {
            throw new IllegalArgumentException("crashThreshold must be positive");
        }
        backoffMillis = backoffMillis.clone();
    }

    long delayFor(int consecutiveFailureRestarts) {
        return backoffMillis[Math.min(consecutiveFailureRestarts, backoffMillis.length - 1)];
    }

    @Override
    public long[] backoffMillis() {
        return backoffMillis.clone();
    }
}
