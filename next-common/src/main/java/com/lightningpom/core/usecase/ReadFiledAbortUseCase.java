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
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.Objects;
import java.util.Optional;

/**
 * Answers whether one filed "stop this command" instruction is still waiting to be delivered.
 *
 * <p>The 202 answer to an abort says the instruction was filed, not that it reached the machine. Until now
 * the only way to ask again was to read the chain, which needs a different permission and tells you what
 * somebody decided rather than what is still pending. This read closes that gap without claiming a third
 * state: a row that is gone was either delivered on a heartbeat or aged out of its window, and this store
 * cannot tell those two apart. The answer is therefore "pending" or "not pending", never "executed".
 *
 * <p>The store keys an instruction by command id alone, because one id names one row for the whole
 * deployment. Filtering on the agent here is what keeps a path naming a different machine from turning
 * this endpoint into a probe for somebody else's instruction; the tenant filter is the store's own first
 * answer. An empty result is deliberately not a 404 - an unknown id must not be distinguishable from
 * one that was delivered, for the same reason the running-command list answers empty rather than 404.
 *
 * <p>Writes nothing to the chain. What an operator may see is bounded by the controller's view, not by this
 * type: the returned {@link CommandAbortStore.Instruction} does carry the free-form reason, and the view is
 * what leaves it out. A second consumer of this use case has to make that choice again rather than inherit it.
 */
public final class ReadFiledAbortUseCase {

    private final CommandAbortStore aborts;

    public ReadFiledAbortUseCase(CommandAbortStore aborts) {
        this.aborts = Objects.requireNonNull(aborts, "aborts");
    }

    public Optional<CommandAbortStore.Instruction> read(
            Principal caller, TenantId tenant, AgentId agent, String commandId) {
        RoleBasedAuthorizer.require(caller, Action.READ_COMMANDS, tenant);
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(commandId, "commandId");
        RoleBasedAuthorizer.requireRow(caller, Action.READ_COMMANDS, ResourceType.AGENT, tenant, agent.value(), null);
        return aborts.find(tenant, commandId).filter(filed -> filed.agent().equals(agent));
    }
}
