/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.agent.session;

import java.time.Duration;
import java.util.Random;

/**
 * Exponential backoff with jitter for re-opening a lost agent session.
 *
 * <p>Jitter exists so that a control plane coming back up is not greeted by every agent on every
 * machine at the same instant. The randomness is injected so tests can assert the schedule exactly.
 */
public final class ReconnectPolicy {

    private final Duration initial;
    private final Duration ceiling;
    private final double jitterRatio;
    private final Random random;

    private int delaysIssued;

    public ReconnectPolicy(Duration initial, Duration ceiling, double jitterRatio, Random random) {
        if (initial.isNegative() || initial.isZero()) {
            throw new IllegalArgumentException("initial delay must be positive");
        }
        if (ceiling.compareTo(initial) < 0) {
            throw new IllegalArgumentException("ceiling must not be below the initial delay");
        }
        if (jitterRatio < 0 || jitterRatio > 1) {
            throw new IllegalArgumentException("jitterRatio must be between 0 and 1");
        }
        this.initial = initial;
        this.ceiling = ceiling;
        this.jitterRatio = jitterRatio;
        this.random = random;
    }

    public static ReconnectPolicy standard() {
        return new ReconnectPolicy(Duration.ofSeconds(1), Duration.ofMinutes(1), 0.2, new Random());
    }

    /**
     * Waits called in order, doubling up to the ceiling, then staying at the ceiling.
     */
    public Duration nextDelay() {
        Duration base = initial.multipliedBy(1L << Math.min(delaysIssued, 30));
        if (base.compareTo(ceiling) > 0 || base.isNegative()) {
            base = ceiling;
        }
        delaysIssued++;

        long spread = (long) (base.toMillis() * jitterRatio);
        if (spread == 0) {
            return base;
        }
        long jitter = (long) (spread * 2 * random.nextDouble()) - spread;
        return base.plusMillis(jitter);
    }

    /**
     * Called once a session is live, so the next disconnection starts short again.
     */
    public void resetOnSuccess() {
        delaysIssued = 0;
    }

    public int delaysIssued() {
        return delaysIssued;
    }

    /** The longest wait this policy will issue; the failure-notice throttle uses the same window. */
    public Duration ceiling() {
        return ceiling;
    }
}
