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
package com.lightningpom.observability.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import com.lightningpom.protocol.NodeMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The daily cleanup's claim/delete/finish order, and the two ways it must not mark the day done. */
class MetricHistoryCleanupSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");

    @Test
    void aWonLeaseDeletesBothWindowsAndStampsTheDay() {
        History history = new History(true);
        MetricHistoryCleanupScheduler scheduler =
                new MetricHistoryCleanupScheduler(history, Duration.ofHours(24), Duration.ofDays(7), Clock.systemUTC());

        scheduler.tick(NOW);

        assertEquals(NOW.minus(Duration.ofHours(24)), history.rawCutoff);
        assertEquals(NOW.minus(Duration.ofDays(7)), history.rollupCutoff);
        assertEquals(NOW, history.finishedAt);
        assertEquals(NOW.minus(Duration.ofHours(24)), history.dueBefore, "the day's due boundary is 24h back");
    }

    @Test
    void aLeaseHeldByAnotherInstanceDoesNothing() {
        History history = new History(false);
        MetricHistoryCleanupScheduler scheduler =
                new MetricHistoryCleanupScheduler(history, Duration.ofHours(24), Duration.ofDays(7), Clock.systemUTC());

        scheduler.tick(NOW);

        assertNull(history.rawCutoff, "a lost claim must not delete anything");
        assertNull(history.finishedAt);
    }

    @Test
    void aFailedDeleteLeavesTheDayUnfinishedForTheNextOwner() {
        History history = new History(true);
        history.failDelete = true;
        MetricHistoryCleanupScheduler scheduler =
                new MetricHistoryCleanupScheduler(history, Duration.ofHours(24), Duration.ofDays(7), Clock.systemUTC());

        scheduler.tick(NOW);

        assertTrue(history.deleteAttempted);
        assertNull(history.finishedAt, "the lease is left to expire so the work happens again");
    }

    @Test
    void zeroRetentionIsNotAConfigurationThatQuietlyDeletesEverything() {
        History zeroRaw = new History(true);
        new MetricHistoryCleanupScheduler(zeroRaw, Duration.ZERO, Duration.ofDays(7), Clock.systemUTC()).tick(NOW);
        assertNull(zeroRaw.rawCutoff, "a zero window is refused before any delete runs");
        assertNull(zeroRaw.finishedAt);

        History zeroRollup = new History(true);
        new MetricHistoryCleanupScheduler(zeroRollup, Duration.ofHours(24), Duration.ZERO, Clock.systemUTC()).tick(NOW);
        assertNull(zeroRollup.rollupCutoff);
        assertNull(zeroRollup.finishedAt);
    }

    private static final class History implements MetricHistoryStore {
        private final boolean claims;
        private Instant rawCutoff;
        private Instant rollupCutoff;
        private Instant dueBefore;
        private Instant finishedAt;
        private boolean failDelete;
        private boolean deleteAttempted;

        private History(boolean claims) {
            this.claims = claims;
        }

        @Override
        public void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample) {}

        @Override
        public List<MetricPoint> samples(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
            return List.of();
        }

        @Override
        public List<MetricPoint> rollups(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
            return List.of();
        }

        @Override
        public boolean claimCleanup(String owner, Instant now, Instant leaseUntil, Instant dueBefore) {
            this.dueBefore = dueBefore;
            return claims;
        }

        @Override
        public int deleteRawBefore(Instant cutoff) {
            deleteAttempted = true;
            if (failDelete) {
                throw new IllegalStateException("the database is gone");
            }
            rawCutoff = cutoff;
            return 1;
        }

        @Override
        public int deleteRollupBefore(Instant cutoff) {
            rollupCutoff = cutoff;
            return 2;
        }

        @Override
        public boolean finishCleanup(String owner, Instant finishedAt) {
            this.finishedAt = finishedAt;
            return true;
        }
    }
}
