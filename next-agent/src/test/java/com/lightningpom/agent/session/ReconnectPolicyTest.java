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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ReconnectPolicyTest {

    private static ReconnectPolicy noJitter(Duration initial, Duration ceiling) {
        return new ReconnectPolicy(initial, ceiling, 0, new Random(1));
    }

    @Test
    void doublesUntilTheCeilingThenStaysThere() {
        ReconnectPolicy policy = noJitter(Duration.ofSeconds(1), Duration.ofSeconds(8));

        assertEquals(Duration.ofSeconds(1), policy.nextDelay());
        assertEquals(Duration.ofSeconds(2), policy.nextDelay());
        assertEquals(Duration.ofSeconds(4), policy.nextDelay());
        assertEquals(Duration.ofSeconds(8), policy.nextDelay());
        assertEquals(Duration.ofSeconds(8), policy.nextDelay());
        assertEquals(Duration.ofSeconds(8), policy.nextDelay());
        assertEquals(6, policy.delaysIssued());
    }

    @Test
    void aLongFailureRunDoesNotOverflowIntoANegativeWait() {
        ReconnectPolicy policy = noJitter(Duration.ofSeconds(30), Duration.ofMinutes(5));

        Duration last = null;
        for (int attempt = 0; attempt < 80; attempt++) {
            last = policy.nextDelay();
        }
        assertEquals(Duration.ofMinutes(5), last);
        assertTrue(policy.nextDelay().isPositive());
    }

    @Test
    void jitterStaysWithinTheDeclaredBand() {
        ReconnectPolicy policy = new ReconnectPolicy(Duration.ofSeconds(4), Duration.ofSeconds(4), 0.25, new Random(7));

        for (int attempt = 0; attempt < 50; attempt++) {
            Duration delay = policy.nextDelay();
            assertTrue(delay.compareTo(Duration.ofSeconds(3)) >= 0, "below the band: " + delay);
            assertTrue(delay.compareTo(Duration.ofSeconds(5)) <= 0, "above the band: " + delay);
        }
    }

    @Test
    void successResetsTheSchedule() {
        ReconnectPolicy policy = noJitter(Duration.ofSeconds(1), Duration.ofMinutes(1));
        policy.nextDelay();
        policy.nextDelay();
        assertEquals(2, policy.delaysIssued());

        policy.resetOnSuccess();

        assertEquals(0, policy.delaysIssued());
        assertEquals(Duration.ofSeconds(1), policy.nextDelay());
    }

    /**
     * The storm case, at the only level this build can prove it: a fleet that lost the platform in the same
     * instant does not come back in the same instant.
     *
     * <p>Why it matters more than the per-agent schedule: a restart is exactly the event that drops every
     * agent at once, so a policy that is well behaved per agent but deterministic across a fleet would put
     * every machine on one control plane in the same millisecond, and the reconnect would be the outage.
     * The band is the standard policy's own (1 s ± 20%), so this asserts the shipped numbers rather than a
     * made-up schedule.
     *
     * <p>The seeds are drawn from one {@link Random} instead of being 0..fleet-1, and that is not tidiness:
     * {@code java.util.Random}'s first draw is very nearly linear in a nearby seed, so a fleet seeded
     * 0,1,2,… bunches into an 18 ms window and this case would be measuring the JDK's seeding rather than
     * this policy's jitter. What that leaves unanswered is written down rather than hidden: two agents
     * started in the same nanosecond on one host is a deployment question, and the production policy seeds
     * itself from the system clock precisely because it does not expect to be told a small integer.
     *
     * <p>What it does not prove: that the operating system delivers those timers where promised, or that a
     * real network spreads the arrivals further. Those are the deployment's witnesses, not this one's.
     */
    @Test
    void aFleetThatLostThePlatformTogetherDoesNotComeBackTogether() {
        int fleet = 500;
        int rounds = 5;
        List<ReconnectPolicy> agents = new ArrayList<>();
        Random seeds = new Random(20261121L);
        for (int agent = 0; agent < fleet; agent++) {
            agents.add(new ReconnectPolicy(
                    Duration.ofSeconds(1), Duration.ofMinutes(1), 0.2, new Random(seeds.nextLong())));
        }

        long firstMin = Long.MAX_VALUE;
        long firstMax = Long.MIN_VALUE;
        List<Long> firstDelays = new ArrayList<>();
        for (ReconnectPolicy agent : agents) {
            long delay = agent.nextDelay().toMillis();
            firstMin = Math.min(firstMin, delay);
            firstMax = Math.max(firstMax, delay);
            firstDelays.add(delay);
        }

        // The band is 800..1200 ms: a fleet spread over its width cannot arrive as one wave.
        assertTrue(firstMin >= 800 && firstMax <= 1_200, "outside the declared band: " + firstMin + ".." + firstMax);
        assertTrue(
                firstMax - firstMin >= 200,
                "the fleet converged into a " + (firstMax - firstMin) + " ms window: jitter is not spreading it");
        // Collisions are expected rather than suspicious: 500 draws over a 400 ms band collide the way the
        // birthday problem says they will (about 285 distinct), so this is a floor against a collapsed band,
        // not a claim that every agent picked its own millisecond.
        assertTrue(
                new HashSet<>(firstDelays).size() >= fleet / 2,
                "only " + new HashSet<>(firstDelays).size() + " of " + fleet + " agents picked a distinct wait");

        // Arrival buckets, not distinct waits alone: one 50 ms window holds at most a fifth of the fleet.
        assertNoCrowdedBucket(firstDelays, fleet, 0);
        for (int round = 1; round < rounds; round++) {
            List<Long> roundDelays = new ArrayList<>();
            for (ReconnectPolicy agent : agents) {
                roundDelays.add(agent.nextDelay().toMillis());
            }
            assertNoCrowdedBucket(roundDelays, fleet, round);
        }
    }

    private static void assertNoCrowdedBucket(List<Long> delays, int fleet, int round) {
        Map<Long, Integer> buckets = new HashMap<>();
        for (long delay : delays) {
            buckets.merge(delay / 50, 1, Integer::sum);
        }
        int worst = buckets.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        assertTrue(worst <= fleet / 5, "round " + round + " put " + worst + " of " + fleet + " in one 50 ms bucket");
    }

    @Test
    void rejectsUnusableSchedules() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReconnectPolicy(Duration.ZERO, Duration.ofSeconds(8), 0, new Random()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReconnectPolicy(Duration.ofSeconds(8), Duration.ofSeconds(1), 0, new Random()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReconnectPolicy(Duration.ofSeconds(1), Duration.ofSeconds(8), 1.5, new Random()));
    }
}
