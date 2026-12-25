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
package com.lightningpom.asset.core.service;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The tenant's service definitions. Names are unique per (tenant, agent): two machines may each run a "web",
 * but one machine may not have two services spelled the same. The version moves forward on every edit so the
 * agent can refuse a stale frame.
 */
public interface ServiceDefinitionStore {

    /**
     * One page of the tenant's services for a caller's row scope. A service is a fact about a machine, so
     * its scope key is {@code agent_id} and the AGENT resource - not the audit-only {@code created_by} column.
     * AGENT has no SELF rule, so SELF contributes nothing here; CUSTOM ids are agent ids.
     */
    PageResult<ServiceDefinition> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request);

    Optional<ServiceDefinition> find(TenantId tenant, UUID id);

    List<ServiceDefinition> listByAgent(TenantId tenant, UUID agentId);

    void create(ServiceDefinition definition);

    void update(ServiceDefinition definition);

    boolean delete(TenantId tenant, UUID id);
}
