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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The last stage-activity report received from each authenticated agent.
 *
 * <p>Only a real report starts a silence window: an enrolled machine that has never spoken is not silently
 * classified as lost. A claimed silence is audited once, and a later report rearms the next window.
 */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public final class StageActivityRegistry {

    private final Map<Key, State> reports = new ConcurrentHashMap<>();

    public void record(AgentRecord agent, Instant at) {
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(at, "at");
        Key key = new Key(agent.tenant(), agent.id());
        reports.compute(
                key,
                (ignored, current) ->
                        current == null || !at.isBefore(current.lastReportedAt()) ? new State(at, false) : current);
    }

    /** Claims each overdue silence once; callers append its audit before the next scheduled scan. */
    public List<UnreportedAgent> claimUnreported(Instant now, Duration after) {
        Objects.requireNonNull(now, "now");
        if (after == null || after.isNegative() || after.isZero()) {
            throw new IllegalArgumentException("after must be a positive duration");
        }
        List<UnreportedAgent> unreported = new ArrayList<>();
        reports.forEach((key, state) -> {
            if (!state.audited
                    && !now.isBefore(state.lastReportedAt().plus(after))
                    && reports.replace(key, state, new State(state.lastReportedAt(), true))) {
                unreported.add(new UnreportedAgent(key.tenantId(), key.agentId(), state.lastReportedAt()));
            }
        });
        return List.copyOf(unreported);
    }

    public record UnreportedAgent(TenantId tenantId, AgentId agentId, Instant lastReportedAt) {}

    private record Key(TenantId tenantId, AgentId agentId) {}

    private record State(Instant lastReportedAt, boolean audited) {}
}
