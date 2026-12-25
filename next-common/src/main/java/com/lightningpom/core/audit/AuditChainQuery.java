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
package com.lightningpom.core.audit;

import com.lightningpom.core.TenantId;
import java.util.List;

/**
 * Reads audit rows across services, for the one reader that needs more than its own chain.
 *
 * <p>{@link AuditRecorder} is deliberately scoped to the writing service: {@code chainAfter} and
 * {@code chainBefore} read that service's own chain, which is what an anchor keeper or an operator page
 * wants. The audit service is the exception - it verifies every service's chain and lays them side by
 * side into a tenant trajectory. This port gives it that view without widening {@code AuditRecorder}
 * into a cross-tenant, cross-service read surface that every writer would then have to implement.
 */
public interface AuditChainQuery {

    /** The services that currently have a chain head for this tenant, sorted by name. */
    List<String> services(TenantId tenant);

    /** Reads one service's chain forward, with the same cursor and limit contract as {@link AuditRecorder}. */
    List<AuditChainEntry> chainAfter(String service, TenantId tenant, long seq, int limit);

    /** Reads one service's chain backward, newest first. */
    List<AuditChainEntry> chainBefore(String service, TenantId tenant, long seq, int limit);

    /**
     * The tenant's newest events across all services, newest first. This is a trajectory, not a chain:
     * it is ordered by occurrence time and there is no single sequence number across services.
     */
    List<AuditChainEntry> tenantTrail(TenantId tenant, int limit);
}
