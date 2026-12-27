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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import java.util.Locale;

/**
 * The one lookup every use case that names a machine shares.
 *
 * <p>Eight entry points used to spell the same two refusals: an id this tenant does not hold, and a row that was
 * revoked. The pair is not a convenience - it is what keeps every command and transfer from reaching a machine the
 * platform no longer manages - and eight copies of the same two sentences is eight chances for one of them to start
 * saying something different. The words are load-bearing: the session gate and the clients match on them, so they
 * stay exactly as they were.
 *
 * <p>The lookup is split in two because a caller can legitimately need the row of a revoked agent: revocation itself
 * records {@code alreadyRevoked} from that row instead of refusing it. Everything that is about to touch a machine
 * asks for {@link #requireActive}; the one operation about the bookkeeping asks for {@link #lookup}.
 */
final class AgentScope {

    private AgentScope() {}

    /**
     * The active, dispatchable machine named by a request. A runner row is a real machine with a real session,
     * so the reachability refusals do not apply - but nothing in the dispatch, file, terminal or Docker surface
     * can be asked of it, and the session's frame guard answering NOT_SUPPORTED on the wire is the rule arriving
     * at the wrong layer: the operator asked for a machine and the answer should say this one cannot be that.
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

    /**
     * The row alone, revoked or not: a caller that has to describe a machine - notably the revocation that just
     * happened - must be able to read it without the refusal that its own write is about to install.
     */
    static AgentRecord lookup(AgentStore agents, TenantId tenant, AgentId id) {
        return agents.findById(tenant, id)
                .orElseThrow(() -> new AgentUnreachableException("no agent " + id + " for this tenant"));
    }
}
