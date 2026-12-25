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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunWriter;
import java.time.Duration;
import java.time.Instant;

/**
 * The run-level lease: who is allowed to drive a run, until when, and whether a queued run's previous claim
 * has lapsed.
 *
 * <p>The lease is what keeps two instances from advancing the same run. Keeping the timings here rather than in
 * the executor's field list means the answer to "may this instance act" has one home, and a future change to
 * renewal has one place to land.
 */
final class PipelineLeaseManager {

    private final PipelineRunWriter store;
    private final String instanceId;
    private final Duration lease;
    private final Duration heartbeat;

    PipelineLeaseManager(PipelineRunWriter store, String instanceId, Duration lease, Duration heartbeat) {
        this.store = store;
        this.instanceId = instanceId;
        this.lease = lease == null || lease.isNegative() || lease.isZero() ? Duration.ofSeconds(90) : lease;
        this.heartbeat =
                heartbeat == null || heartbeat.isNegative() || heartbeat.isZero() ? Duration.ofSeconds(15) : heartbeat;
    }

    Duration lease() {
        return lease;
    }

    Duration heartbeatInterval() {
        return heartbeat;
    }

    /** A queued run whose previous claim has not lapsed is left to the instance that holds it. */
    boolean queuedLeaseLapsed(PipelineRun run, Instant now) {
        return run.leaseExpiresAt() != null && now.isAfter(run.leaseExpiresAt());
    }

    Instant claimUntil(Instant now) {
        return now.plus(lease);
    }

    /** Claims a queued run for this instance; false means another instance won the race. */
    boolean claimQueued(PipelineRun run, Instant now) {
        return store.claimRun(run.tenantId(), run.id(), run.fencingToken(), instanceId, claimUntil(now), now);
    }

    /** Renews the lease of a run this instance is driving; false means the lease is no longer ours. */
    boolean heartbeat(PipelineRun run, Instant now) {
        return store.heartbeatRun(run.tenantId(), run.id(), run.fencingToken(), instanceId, claimUntil(now), now);
    }
}
