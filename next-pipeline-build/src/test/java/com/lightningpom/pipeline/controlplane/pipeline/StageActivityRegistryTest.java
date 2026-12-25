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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class StageActivityRegistryTest {

    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");
    private static final Duration TWO_HEARTBEATS = Duration.ofSeconds(30);
    private static final AgentId AGENT = AgentId.random();
    private static final TenantId TENANT = new TenantId(java.util.UUID.randomUUID());
    private static final AgentRecord RECORD = new AgentRecord(AGENT, TENANT, "runner-1", "00", "1.0.0", AT, AT, null);

    @Test
    void anAgentThatNeverReportedIsNotInventedAsLost() {
        StageActivityRegistry registry = new StageActivityRegistry();

        assertTrue(registry.claimUnreported(AT.plusSeconds(300), TWO_HEARTBEATS).isEmpty());
    }

    @Test
    void twoHeartbeatWindowsAreRequiredAndEachSilenceIsClaimedOnce() {
        StageActivityRegistry registry = new StageActivityRegistry();
        registry.record(RECORD, AT);

        assertTrue(registry.claimUnreported(AT.plusSeconds(29), TWO_HEARTBEATS).isEmpty());
        assertEquals(
                List.of(new StageActivityRegistry.UnreportedAgent(TENANT, AGENT, AT)),
                registry.claimUnreported(AT.plusSeconds(30), TWO_HEARTBEATS));
        assertTrue(registry.claimUnreported(AT.plusSeconds(31), TWO_HEARTBEATS).isEmpty());
    }

    @Test
    void aFreshReportRearmsTheNextSilence() {
        StageActivityRegistry registry = new StageActivityRegistry();
        registry.record(RECORD, AT);
        assertEquals(
                1, registry.claimUnreported(AT.plusSeconds(30), TWO_HEARTBEATS).size());

        registry.record(RECORD, AT.plusSeconds(31));

        assertTrue(registry.claimUnreported(AT.plusSeconds(60), TWO_HEARTBEATS).isEmpty());
        assertEquals(
                1, registry.claimUnreported(AT.plusSeconds(61), TWO_HEARTBEATS).size());
    }

    @Test
    void reportsAreScopedByTenantAsWellAsAgent() {
        StageActivityRegistry registry = new StageActivityRegistry();
        TenantId elsewhere = new TenantId(java.util.UUID.randomUUID());
        AgentRecord otherTenant = new AgentRecord(AGENT, elsewhere, "runner-2", "00", "1.0.0", AT, AT, null);
        registry.record(RECORD, AT);
        registry.record(otherTenant, AT.plusSeconds(10));

        assertEquals(
                List.of(new StageActivityRegistry.UnreportedAgent(TENANT, AGENT, AT)),
                registry.claimUnreported(AT.plusSeconds(30), TWO_HEARTBEATS));
    }
}
