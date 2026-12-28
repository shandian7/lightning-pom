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
package com.lightningpom.identity.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.LoginThrottle;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link LoginThrottle} implementation has to pass.
 *
 * <p>This is the mechanism that makes "a port needs two real adapters" a checkable claim instead of a
 * wish: the memory and the database implementation are held to the same counting rules here, so an
 * operator who switches delivery does not silently get a different lockout policy.
 */
public abstract class LoginThrottleTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-02T00:00:00Z");
    private static final String KEY = LoginThrottle.keyFor("203.0.113.7", "sre_admin", TenantId.STANDALONE);

    /** A throttle with no history in it. */
    protected abstract LoginThrottle freshThrottle();

    @Test
    void aKeyThatNeverFailedIsNotBlocked() {
        assertFalse(isBlocked(freshThrottle(), KEY, BASE_INSTANT, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
    }

    @Test
    void oneFailureShortOfTheLimitStillAllowsTheNextAttempt() {
        LoginThrottle throttle = freshThrottle();

        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            fail(throttle, KEY, BASE_INSTANT.plusSeconds(i));
        }

        assertFalse(isBlocked(
                throttle,
                KEY,
                BASE_INSTANT.plusSeconds(LoginThrottle.MAX_FAILURES),
                LoginThrottle.MAX_FAILURES,
                LoginThrottle.WINDOW));
    }

    @Test
    void reachingTheLimitBlocksTheKey() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);

        assertTrue(isBlocked(
                throttle,
                KEY,
                BASE_INSTANT.plusSeconds(LoginThrottle.MAX_FAILURES),
                LoginThrottle.MAX_FAILURES,
                LoginThrottle.WINDOW));
    }

    @Test
    void failuresStopCountingOnceTheyFallOutOfTheWindow() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);

        Instant afterTheWindow = BASE_INSTANT.plus(LoginThrottle.WINDOW).plusSeconds(1);
        assertFalse(
                isBlocked(throttle, KEY, afterTheWindow, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW),
                "a lockout that never expires is a denial of service");
    }

    @Test
    void aSuccessfulAttemptClearsTheHistory() {
        LoginThrottle throttle = freshThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            fail(throttle, KEY, BASE_INSTANT.plusSeconds(i));
        }
        LoginThrottle.AttemptReservation success = throttle.tryAcquire(
                KEY,
                BASE_INSTANT.plusSeconds(LoginThrottle.MAX_FAILURES),
                LoginThrottle.MAX_FAILURES,
                LoginThrottle.WINDOW);
        assertNotNull(success);

        throttle.clearOnSuccess(success);

        assertFalse(isBlocked(throttle, KEY, BASE_INSTANT, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
    }

    @Test
    void releasingAReservationRefundsOnlyThatAttempt() {
        LoginThrottle throttle = freshThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            fail(throttle, KEY, BASE_INSTANT.plusSeconds(i));
        }
        LoginThrottle.AttemptReservation reservation = throttle.tryAcquire(
                KEY,
                BASE_INSTANT.plusSeconds(LoginThrottle.MAX_FAILURES),
                LoginThrottle.MAX_FAILURES,
                LoginThrottle.WINDOW);
        assertNotNull(reservation);

        throttle.release(reservation);

        assertFalse(isBlocked(throttle, KEY, BASE_INSTANT, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
    }

    @Test
    void aSuccessfulAttemptDoesNotEraseLaterConcurrentFailures() {
        LoginThrottle throttle = freshThrottle();
        LoginThrottle.AttemptReservation first = throttle.tryAcquire(KEY, BASE_INSTANT, 2, LoginThrottle.WINDOW);
        LoginThrottle.AttemptReservation second =
                throttle.tryAcquire(KEY, BASE_INSTANT.plusSeconds(1), 2, LoginThrottle.WINDOW);
        assertNotNull(first);
        assertNotNull(second);

        throttle.clearOnSuccess(first);

        assertNotNull(throttle.tryAcquire(KEY, BASE_INSTANT.plusSeconds(2), 2, LoginThrottle.WINDOW));
        assertNull(throttle.tryAcquire(KEY, BASE_INSTANT.plusSeconds(3), 2, LoginThrottle.WINDOW));
    }

    @Test
    void blockingOneKeyLeavesEveryOtherKeyAlone() {
        LoginThrottle throttle = freshThrottle();
        failUntilLimit(throttle);
        String elsewhere = LoginThrottle.keyFor("198.51.100.4", "sre_admin", TenantId.STANDALONE);

        assertTrue(isBlocked(throttle, KEY, BASE_INSTANT, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
        assertFalse(isBlocked(throttle, elsewhere, BASE_INSTANT, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
    }

    /** The account ceiling is what an address pool cannot outrun. */
    @Test
    void theAccountCeilingCountsAcrossAddresses() {
        LoginThrottle throttle = freshThrottle();
        String account = LoginThrottle.accountKeyForLogin("sre_admin");
        Instant at = BASE_INSTANT.plusSeconds(1);

        for (int i = 0; i < LoginThrottle.ACCOUNT_MAX_FAILURES - 1; i++) {
            fail(throttle, account, at.plusSeconds(i));
        }
        assertFalse(isBlocked(throttle, account, at, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW));

        fail(throttle, account, at.plusSeconds(LoginThrottle.ACCOUNT_MAX_FAILURES));
        assertTrue(isBlocked(
                throttle,
                account,
                at.plusSeconds(LoginThrottle.ACCOUNT_MAX_FAILURES),
                LoginThrottle.ACCOUNT_MAX_FAILURES,
                LoginThrottle.ACCOUNT_WINDOW));
    }

    @Test
    void sourceKeysCarryTenantWhileGlobalAccountKeysDoNotAcceptIt() {
        TenantId other = new TenantId(UUID.randomUUID());
        assertFalse(LoginThrottle.keyFor("203.0.113.7", "sre_admin", TenantId.STANDALONE)
                .equals(LoginThrottle.keyFor("203.0.113.7", "sre_admin", other)));
        assertTrue(LoginThrottle.accountKeyForLogin("sre_admin").matches("[0-9a-f]{64}"));
        assertTrue(LoginThrottle.accountKeyForUser("u-1").matches("[0-9a-f]{64}"));
    }

    @Test
    void theProvedAccountKeyIsTheSameShapeAndASeparateSpace() {
        String proved = LoginThrottle.accountKeyForUser("u-1");
        String typed = LoginThrottle.accountKeyForLogin("u-1");

        assertTrue(proved.matches("[0-9a-f]{64}"), proved);
        assertFalse(proved.equals(typed), "a login name and a user id are different spaces even when they look alike");
        assertFalse(proved.equals(KEY), "the account key is not the source key");
    }

    @Test
    void theKeyCarriesNeitherTheAddressNorTheLoginName() {
        assertFalse(KEY.contains("203.0.113.7"), KEY);
        assertFalse(KEY.contains("sre_admin"), KEY);
        assertTrue(KEY.matches("[0-9a-f]{64}"), KEY);
    }

    @Test
    void concurrentAcquisitionsCannotPassTheCeiling() throws InterruptedException, ExecutionException {
        LoginThrottle throttle = freshThrottle();
        int ceiling = 8;
        int callers = 32;
        ExecutorService executor = Executors.newFixedThreadPool(
                callers, Thread.ofPlatform().name("login-throttle-tck-", 0).factory());
        try {
            List<Callable<Boolean>> attempts = IntStream.range(0, callers)
                    .mapToObj(_ -> (Callable<Boolean>)
                            () -> throttle.tryAcquire(KEY, BASE_INSTANT, ceiling, LoginThrottle.WINDOW) != null)
                    .toList();
            int admitted = 0;
            for (Future<Boolean> answer : executor.invokeAll(attempts)) {
                if (answer.get()) {
                    admitted++;
                }
            }
            assertEquals(ceiling, admitted, "concurrent callers passed the atomic ceiling");
        } finally {
            executor.shutdownNow();
        }
    }

    private static boolean isBlocked(LoginThrottle throttle, String key, Instant at, int maxFailures, Duration window) {
        LoginThrottle.AttemptReservation reservation = throttle.tryAcquire(key, at, maxFailures, window);
        if (reservation == null) {
            return true;
        }
        throttle.release(reservation);
        return false;
    }

    private static void fail(LoginThrottle throttle, String key, Instant at) {
        assertNotNull(throttle.tryAcquire(key, at, Integer.MAX_VALUE, LoginThrottle.ACCOUNT_WINDOW));
    }

    private static void failUntilLimit(LoginThrottle throttle) {
        for (int i = 0; i < LoginThrottle.MAX_FAILURES; i++) {
            assertNotNull(throttle.tryAcquire(
                    KEY, BASE_INSTANT.plusSeconds(i), LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW));
        }
    }
}
