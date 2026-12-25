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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;

/**
 * The fleet as one tenant sees it.
 *
 * <p>Reads are deliberately not written into the audit chain. The chain records changes and the people
 * who made them; a trail of every list call would be both unbounded — anyone with read access decides
 * how much to append — and useless as evidence, because it says nothing about the machines.
 */
public final class ListAgentsUseCase {

    private final AgentStore agents;

    public ListAgentsUseCase(AgentStore agents) {
        this.agents = agents;
    }

    /**
     * The fleet as one page. The scope goes to the store rather than filtering its answer here:
     * a page of twenty rows filtered down to three is not a page of three, and the total would count
     * machines the caller cannot see.
     */
    public PageResult<AgentRecord> page(Principal caller, TenantId tenant, String query, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_AGENTS, ResourceType.AGENT, tenant);
        return agents.page(tenant, scope, caller.id(), trimToNull(query), request);
    }

    /** A blank search is no search: keeping it out of the predicate leaves the unfiltered page identical. */
    private static String trimToNull(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return query.trim();
    }
}
