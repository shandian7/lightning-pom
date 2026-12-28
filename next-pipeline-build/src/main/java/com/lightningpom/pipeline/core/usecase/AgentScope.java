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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import java.util.Locale;

/**
 * The one lookup this module's release path shares.
 *
 * <p>The shared kernel keeps the same helper for the command and transfer entries, but it is not visible
 * across a module boundary, so the release path carries its own copy of the two refusals: an id this tenant
 * does not hold, and a row that was revoked or is a runner rather than a dispatchable machine. The words are
 * load-bearing - the session gate and the clients match on them - so they are kept exactly as the kernel
 * states them.
 */
final class AgentScope {

    private AgentScope() {}

    /**
     * The active, dispatchable machine named by a request.
     *
     * @throws AgentUnreachableException when this tenant has no such agent, or the agent was revoked
     * @throws AgentNotDispatchableException when the row is a runner, which no request here may address
     */
    static AgentRecord requireActive(AgentStore agents, TenantId tenant, AgentId id) {
        AgentRecord agent = lookup(agents, tenant, id);
        if (agent.isRevoked()) {
            throw new AgentUnreachableException("agent " + agent.name() + " is revoked");
        }
        if (agent.kind() != SubjectKind.AGENT) {
            throw new AgentNotDispatchableException("agent " + agent.name() + " is a "
                    + agent.kind().name().toLowerCase(Locale.ROOT) + " runner, not a dispatchable machine");
        }
        return agent;
    }

    /** The row alone, revoked or not. */
    static AgentRecord lookup(AgentStore agents, TenantId tenant, AgentId id) {
        return agents.findById(tenant, id)
                .orElseThrow(() -> new AgentUnreachableException("no agent " + id + " for this tenant"));
    }
}
