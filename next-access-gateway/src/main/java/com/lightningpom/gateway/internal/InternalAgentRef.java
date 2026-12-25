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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;

/**
 * The agent one internal execution call names: its owning tenant and its id.
 *
 * <p>The gateway owns the live session, not the roster; the roster is the shared platform table, so this
 * service reads the same record the calling service holds and refuses a pair that names no agent.
 */
public record InternalAgentRef(String tenantId, String agentId) {

    /** The roster record for this pair, or {@link AgentNotFoundException} when it names nobody. */
    public AgentRecord resolve(AgentStore agents) {
        if (tenantId == null || tenantId.isBlank() || agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("an internal execution call needs both tenantId and agentId");
        }
        TenantId tenant = TenantId.parse(tenantId);
        AgentId id = AgentId.parse(agentId);
        return agents.findById(tenant, id)
                .orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
    }
}
