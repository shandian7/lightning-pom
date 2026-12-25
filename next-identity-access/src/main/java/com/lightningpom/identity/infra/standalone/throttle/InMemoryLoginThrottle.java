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

import com.lightningpom.core.port.LoginThrottle;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The standalone throttle: counters in memory, nothing on disk.
 *
 * <p>A single box restarts rarely and has no second instance to disagree with, while an unauthenticated
 * attacker can produce as many failed attempts as they like. Making each of those a database write on a
 * one-writer SQLite file would hand them the cheapest possible way to slow the control plane down.
 * Losing the counters on a restart is the trade, and it is a trade only a standalone deployment can
 * afford to make.
 */
public final class InMemoryLoginThrottle implements LoginThrottle {

    /**
     * How many distinct keys the map may hold. An unauthenticated guesser can fail logins under as many
     * random names as it likes, and each one is a key that never gets the successful-login clear: without
     * a ceiling the map is an OOM with a login form in front of it.
     */
    static final int MAX_KEYS = 10_000;

    /**
     * How many failures between the fleet-wide sweeps. This sweep runs on the unauthenticated path, and
     * without the cadence every failed login would pay a full walk of every key the guesser had ever
     * produced - the same amplification its database twin throttled away in {@code JdbcLoginThrottle},
     * carried in memory instead. Between sweeps the map carries a bounded amount of extra litter.
     */
    static final int SWEEP_EVERY = 64;

    /**
     * How far past {@link #MAX_KEYS} the map may drift before the trim pays for itself. A trim past the
     * ceiling used to run on every failure once the ceiling was crossed - a full sort of ten thousand
     * entries per failed login, which is the attacker's own growth priced onto every request. With the
     * slack, two trims are at least this many writes apart, and the price is amortized the same way.
     */
    static final int TRIM_SLACK = 512;

    /** Values are replaced, never mutated, so readers never observe a partially updated history. */
    private final Map<String, List<Failure>> failures = new ConcurrentHashMap<>();

    private final AtomicInteger writesUntilSweep = new AtomicInteger(SWEEP_EVERY);
    private final AtomicLong sequence = new AtomicLong();

    private record Failure(long sequence, Instant at) {}

    @Override
    public AttemptReservation tryAcquire(String key, Instant at, int maxFailures, Duration window) {
        AttemptReservation[] reserved = new AttemptReservation[1];
        failures.compute(key, (_, history) -> {
            Instant windowStart = at.minus(window);
            List<Failure> merged = new ArrayList<>(history == null ? List.of() : history);
            merged.removeIf(failure -> failure.at().isBefore(windowStart));
            if (merged.size() >= maxFailures) {
                return List.copyOf(merged);
            }
            Failure failure = new Failure(sequence.incrementAndGet(), at);
            merged.add(failure);
            reserved[0] = new AttemptReservation(key, failure.sequence());
            return List.copyOf(merged);
        });
        if (reserved[0] != null) {
            sweepIfDue(at);
        }
        return reserved[0];
    }

    @Override
    public void release(AttemptReservation reservation) {
        failures.computeIfPresent(reservation.key(), (_, history) -> {
            List<Failure> kept = history.stream()
                    .filter(failure -> failure.sequence() != reservation.sequence())
                    .toList();
            return kept.isEmpty() ? null : kept;
        });
    }

    @Override
    public void clearOnSuccess(AttemptReservation reservation) {
        failures.computeIfPresent(reservation.key(), (_, history) -> {
            List<Failure> kept = history.stream()
                    .filter(failure -> failure.sequence() > reservation.sequence())
                    .toList();
            return kept.isEmpty() ? null : kept;
        });
    }

    /** How many distinct keys the map currently tracks; the test that guards the ceiling reads it. */
    int keys() {
        return failures.size();
    }

    private void sweepIfDue(Instant at) {
        if (writesUntilSweep.decrementAndGet() <= 0) {
            writesUntilSweep.set(SWEEP_EVERY);
            evictStale(at);
        }
        if (failures.size() > MAX_KEYS + TRIM_SLACK) {
            trimToCapacity();
        }
    }

    /**
     * Drops the keys whose last failure is older than the longest window any caller asks about: their
     * counters cannot block anybody, so they are only memory. The database twin of this sweep is the
     * global half of {@code JdbcLoginThrottle.tryAcquire}.
     */
    private void evictStale(Instant at) {
        Instant staleBefore = at.minus(LoginThrottle.ACCOUNT_WINDOW);
        failures.entrySet().removeIf(entry -> {
            List<Failure> history = entry.getValue();
            return history.isEmpty() || history.getLast().at().isBefore(staleBefore);
        });
    }

    /**
     * The hard ceiling for the case the sweep cannot help with: more distinct fresh keys than the map's
     * budget, amortized by the slack above rather than paid per write. The first key dropped is the one with
     * the fewest failures in its own history, and only then the least recently failing one. Eviction order
     * matters for correctness here, not just for memory: an account that already has several failures is the
     * counter a guesser would like to reset, and a flood of one-failure names must not evict it. Keys at or
     * past half the account ceiling are exempt outright - a counter that deep is worth a guesser's whole
     * flood, and losing it is exactly the reset the flood was for. That makes the ceiling soft under an
     * exemption-heavy map, deliberately: the keys it keeps alive are the ones whose loss the attacker wanted.
     *
     * <p>The remove is the two-argument one, so a key the trim's snapshot saw is not deleted out from under a
     * successful login that cleared and re-created it while the sort was running. A key cleared by a
     * successful login has no history and is therefore never a candidate.
     */
    private void trimToCapacity() {
        int excess = failures.size() - MAX_KEYS;
        if (excess <= 0) {
            return;
        }
        failures.entrySet().stream()
                .filter(entry -> entry.getValue().size() < LoginThrottle.ACCOUNT_MAX_FAILURES / 2)
                .sorted(Comparator.comparingInt((Map.Entry<String, List<Failure>> entry) ->
                                entry.getValue().size())
                        .thenComparingLong(
                                entry -> entry.getValue().getLast().at().toEpochMilli()))
                .limit(excess)
                .toList()
                .forEach(entry -> failures.remove(entry.getKey(), entry.getValue()));
    }
}
