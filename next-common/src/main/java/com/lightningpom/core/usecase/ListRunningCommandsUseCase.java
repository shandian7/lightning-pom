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
package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.RunningCommandStore.Running;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/**
 * What one machine said it is running, as its own words, to whoever the tenant lets look.
 *
 * <p>This is the read half of the mirror the heartbeat writes, and it exists because the write alone is not
 * enough: an operator on any instance can file an abort for a command, but a request needs an id, and until
 * now the only places an id appeared were a completion response and an audit row - both of which arrive after
 * the command is over. Reading the mirror is what makes aborting something still running reachable from the
 * instance that did not dispatch it.
 *
 * <p>What is deliberately not here: {@code argv}. An id, an agent and two timestamps let someone stop or
 * notice something; a command line names paths, hosts and sometimes secrets on a customer machine, and this
 * list is readable by the monitoring role. The bound is the type - {@link Running} has no field to leak - so
 * adding one later is a change someone has to make on purpose.
 *
 * <p>An unknown or never-beating agent answers with an empty list, the same way transfers do. The mirror has
 * no opinion about whether an id is real, and this endpoint must not become a probe for that question.
 *
 * <p>An empty list on its own still could not say whether the machine is idle or never promised a report, so
 * the answer carries the persisted advertisement beside the rows. The capability itself lives on whichever
 * instance holds the socket; this is the fact that lets any instance answer the question.
 *
 * <p>Writes nothing to the chain: liveness is state, not something an operator caused.
 */
public final class ListRunningCommandsUseCase {

    /**
     * The widest page this read answers, the same ceiling the transfer list uses: the mirror is polled as a
     * screen, and the list endpoint had no bound while every other list in the delivery did.
     */
    public static final int MAX_PAGE = 200;

    private final RunningCommandStore running;
    private final AgentStore agents;

    public ListRunningCommandsUseCase(RunningCommandStore running, AgentStore agents) {
        this.running = running;
        this.agents = agents;
    }

    /**
     * The rows and the one fact that says what an empty row list means. Both are read under the same
     * authorization, so the advertisement cannot become a second, separately grantable way to ask about a
     * machine.
     */
    public record Mirror(boolean runningCommandsAdvertised, List<Running> commands) {}

    public Mirror list(Principal caller, TenantId tenant, AgentId agent, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_COMMANDS, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.READ_COMMANDS, ResourceType.AGENT, tenant, agent.value(), null);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE + ", got " + limit);
        }
        return new Mirror(agents.runningCommandsAdvertised(tenant, agent), running.list(tenant, agent, limit));
    }
}
