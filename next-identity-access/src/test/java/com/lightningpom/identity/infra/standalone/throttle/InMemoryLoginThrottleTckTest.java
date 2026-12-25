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
package com.lightningpom.identity.infra.standalone.throttle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.identity.tck.LoginThrottleTck;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The standalone adapter against the same rules the clustered one has to pass.
 *
 * <p>The adapter-specific tests below are about the store itself: what happens to the map when failures
 * arrive under names nobody will ever log in as.
 */
class InMemoryLoginThrottleTckTest extends LoginThrottleTck {

    @Override
    protected LoginThrottle freshThrottle() {
        return new InMemoryLoginThrottle();
    }

    /**
     * The growth the per-key prune cannot touch: every key here is fresh, distinct and never coming back,
     * which is exactly what an unauthenticated guesser spraying random login names produces. The map has a
     * ceiling, and the trim that enforces it drops the least recently failing keys first.
     */
    @Test
    void failuresUnderEndlessFreshNamesCannotGrowTheMapWithoutLimit() {
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle();

        for (int i = 0; i < InMemoryLoginThrottle.MAX_KEYS + 2_000; i++) {
            admit(throttle, "guesser-" + i, BASE_INSTANT.plusSeconds(i % 3_000));
        }

        assertTrue(
                throttle.keys() <= InMemoryLoginThrottle.MAX_KEYS + InMemoryLoginThrottle.TRIM_SLACK,
                "the map grew past its ceiling plus the slack the trim amortizes through: " + throttle.keys()
                        + " keys");
    }

    /**
     * The trim that keeps the ceiling must not become the way around the throttle: a flood of fresh
     * one-failure names is the cheapest thing an unauthenticated guesser can produce, and if it evicted the
     * counter of an account already close to its limit, every spray would reset the account it was aimed at.
     * The key with a real failure history therefore outlives the flood.
     */
    @Test
    void evictionKeepsAnAccountAlreadyNearItsLimit() {
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle();
        for (int i = 0; i < 5; i++) {
            admit(throttle, "the-account-under-attack", BASE_INSTANT.plusSeconds(i));
        }
        for (int i = 0; i < InMemoryLoginThrottle.MAX_KEYS + 2_000; i++) {
            admit(throttle, "guesser-" + i, BASE_INSTANT.plusSeconds(10 + i % 3_000));
        }

        assertTrue(
                blocked(
                        throttle,
                        "the-account-under-attack",
                        BASE_INSTANT.plusSeconds(3_000),
                        5,
                        LoginThrottle.ACCOUNT_WINDOW),
                "a flood of one-failure names evicted the counter it was aimed at resetting");
    }

    /**
     * A failure written an hour later retires the keys the window has already forgotten - on the sweep's
     * cadence, not on every write. The sweep runs on the unauthenticated path, and a full walk per failure
     * priced the attacker's own growth onto every request; between sweeps the expired keys are memory
     * nobody can block with. This is the same shape the database twin's throttled sweep is pinned in.
     */
    @Test
    void aLaterFailureRetiresTheKeysTheWindowHasForgottenOnTheSweepCadence() {
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle();
        for (int i = 0; i < 50; i++) {
            admit(throttle, "guesser-" + i, BASE_INSTANT);
        }
        assertEquals(50, throttle.keys());

        Instant anHourAndASecondLater =
                BASE_INSTANT.plus(LoginThrottle.ACCOUNT_WINDOW).plusSeconds(1);
        for (int i = 0; i < InMemoryLoginThrottle.SWEEP_EVERY - 50 - 1; i++) {
            admit(throttle, "someone-real", anHourAndASecondLater.plusMillis(i));
        }
        assertEquals(
                51,
                throttle.keys(),
                "the sweep is throttled, so the fifty expired keys survive failures that have not"
                        + " reached the cadence yet (fifty guesses plus the one real name)");

        admit(throttle, "someone-real", anHourAndASecondLater.plusMillis(InMemoryLoginThrottle.SWEEP_EVERY - 50));
        assertEquals(
                1,
                throttle.keys(),
                "the cadence failure paid for the sweep, and the expired"
                        + " counters belonged to names nobody will ever log in as");
    }

    /**
     * The exemption the trim owes the attack it exists to survive: a counter at half the account ceiling is
     * exactly what a flood of fresh names would like to evict, and depth alone keeps it. Reaching the
     * exemption layer costs a guesser one full ceiling's worth of attempts per key, which is the cost the
     * counter exists to impose - the trim must not undo it for free.
     */
    @Test
    void aCounterAtHalfTheCeilingSurvivesTheFloodTheTrimWasBuiltFor() {
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle();
        int exemptDepth = LoginThrottle.ACCOUNT_MAX_FAILURES / 2;
        for (int i = 0; i < exemptDepth; i++) {
            admit(throttle, "the-account-under-attack", BASE_INSTANT.plusSeconds(i));
        }
        // The flood around the counter is itself exemption-deep: every filler key carries more failures
        // than the exemption allows the trim to touch, so the only candidates under the ceiling are the
        // shallow layer - and the victim lives past a trim that would have reached it without the rule.
        int shallow = 100;
        for (int i = 0; i < shallow; i++) {
            admit(throttle, "shallow-" + i, BASE_INSTANT.plusSeconds(100 + i));
        }
        for (int i = 0; i < InMemoryLoginThrottle.MAX_KEYS + InMemoryLoginThrottle.TRIM_SLACK; i++) {
            for (int j = 0; j < exemptDepth + 5; j++) {
                admit(throttle, "deep-" + i, BASE_INSTANT.plusSeconds(200 + i % 3_000 + j));
            }
        }

        assertTrue(
                blocked(
                        throttle,
                        "the-account-under-attack",
                        BASE_INSTANT.plusSeconds(3_600),
                        exemptDepth,
                        LoginThrottle.ACCOUNT_WINDOW),
                "a flood deep enough to reach the exemption layer evicted the counter the trim was built to keep");
    }

    private static void admit(LoginThrottle throttle, String key, Instant at) {
        assertNotNull(throttle.tryAcquire(key, at, Integer.MAX_VALUE, LoginThrottle.ACCOUNT_WINDOW));
    }

    private static boolean blocked(LoginThrottle throttle, String key, Instant at, int maxFailures, Duration window) {
        LoginThrottle.AttemptReservation reservation = throttle.tryAcquire(key, at, maxFailures, window);
        if (reservation == null) {
            return true;
        }
        throttle.release(reservation);
        return false;
    }
}
