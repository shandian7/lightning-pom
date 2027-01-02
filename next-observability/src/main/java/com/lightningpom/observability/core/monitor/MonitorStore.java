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
package com.lightningpom.observability.core.monitor;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence of monitor items, their check history and their notification queue. Every read is scoped by
 * tenant; the scheduler's two cross-tenant reads ({@link #tenantsWithDue}, {@link #pending}) are the only
 * platform-wide queries and they return identifiers or rows the worker must act on, never operator views.
 */
public interface MonitorStore {

    List<MonitorItem> list(TenantId tenant);

    Optional<MonitorItem> find(TenantId tenant, UUID id);

    boolean nameTaken(TenantId tenant, String name, UUID exceptId);

    void create(MonitorItem item);

    /** Replaces the configuration and channel routing of an existing item, keeping its state columns. */
    void update(MonitorItem item);

    void delete(TenantId tenant, UUID id);

    List<TenantId> tenantsWithDue(Instant now);

    List<MonitorItem> due(TenantId tenant, Instant now, int limit);

    /**
     * Claims one due run by moving {@code next_check_at} from the value this pass read to the new one. Returns
     * false when another instance claimed it first, which is what keeps two instances from both probing it.
     */
    boolean claim(TenantId tenant, UUID id, Instant expectedNextCheckAt, Instant newNextCheckAt);

    /** Appends the history row and writes back the item's transition memory. */
    void recordCheck(MonitorCheck check, MonitorItem stateAfter);

    List<MonitorCheck> checks(TenantId tenant, UUID itemId, Long fromEpochMillis, Long toEpochMillis, int limit);

    int pruneChecks(long beforeEpochMillis);

    void enqueue(MonitorNotification notification);

    List<MonitorNotification> pending(int limit);

    List<MonitorNotification> notifications(TenantId tenant, UUID itemId, int limit);

    void settleNotification(
            TenantId tenant, UUID id, MonitorNotification.Status status, int attempts, String error, Instant sentAt);
}
