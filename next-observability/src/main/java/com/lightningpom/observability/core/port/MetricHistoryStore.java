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
package com.lightningpom.observability.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.protocol.NodeMetrics;
import java.time.Instant;
import java.util.List;

/**
 * The machine metric history: the raw sample append and the state the daily cleanup lease reads.
 *
 * <p>The write half appends one validated protocol sample and updates the 5-minute rollup in the same unit of
 * work. A duplicate sample at the same instant is the same fact arriving twice - the agent may resend after a
 * reconnect - so a store drops it without touching the rollup.
 *
 * <p>The cleanup methods are deliberately on this port rather than in the scheduler: the claim is a conditional
 * update in the database, and an adapter without a database (tests, a future in-memory delivery) answers false
 * and keeps nothing. The read half arrives with the history route; keeping it off this port until there is a
 * caller is the same rule {@code PortMethodWiringInventoryTest} holds every other port to.
 */
public interface MetricHistoryStore {

    /**
     * Appends one sample and folds it into its 5-minute rollup. Must not throw for a duplicate at the same
     * instant; may throw for a real storage failure, which the session logs and otherwise ignores.
     */
    void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample);

    /**
     * Claims the daily cleanup for {@code owner}. Succeeds only when no unexpired lease is held and the last
     * completed cleanup is older than {@code dueBefore}; the caller that wins runs the deletes and then calls
     * {@link #finishCleanup(String, Instant)}.
     */
    boolean claimCleanup(String owner, Instant now, Instant leaseUntil, Instant dueBefore);

    /** Deletes raw samples older than {@code cutoff}; returns the number of rows. */
    int deleteRawBefore(Instant cutoff);

    /** Deletes rollup buckets older than {@code cutoff}; returns the number of rows. */
    int deleteRollupBefore(Instant cutoff);

    /**
     * Marks the cleanup finished for its owner: stamps the time and releases the lease. A conditional update,
     * so a lease that expired and was taken over by another instance is not stamped by the late owner.
     */
    boolean finishCleanup(String owner, Instant finishedAt);

    /** Raw samples in [from, to], oldest first, at most {@code limit} points. */
    List<MetricPoint> samples(TenantId tenant, AgentId agent, Instant from, Instant to, int limit);

    /** 5-minute buckets in [from, to], oldest first, at most {@code limit} points (not rows). */
    List<MetricPoint> rollups(TenantId tenant, AgentId agent, Instant from, Instant to, int limit);

    /** The shape tests and machines without a history store use: samples are simply not kept. */
    static MetricHistoryStore disabled() {
        return new MetricHistoryStore() {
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
                return false;
            }

            @Override
            public int deleteRawBefore(Instant cutoff) {
                return 0;
            }

            @Override
            public int deleteRollupBefore(Instant cutoff) {
                return 0;
            }

            @Override
            public boolean finishCleanup(String owner, Instant finishedAt) {
                return false;
            }
        };
    }
}
