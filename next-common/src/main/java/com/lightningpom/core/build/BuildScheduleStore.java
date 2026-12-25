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
package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The lease rows behind scheduled builds: one per configuration that carries a cron expression. */
public interface BuildScheduleStore {

    /** One due row as a scan sees it; the claiming scan then asks the store to take the lease. */
    record DueSchedule(TenantId tenant, UUID configId, Instant nextFireAt) {}

    /**
     * Writes or refreshes the timer for one configuration. A null/blank cron removes the row: a configuration
     * without a schedule has nothing to tick.
     */
    void upsert(TenantId tenant, UUID configId, String cron, Instant nextFireAt);

    void delete(TenantId tenant, UUID configId);

    /** Due rows whose lease is absent or expired, oldest first. */
    List<DueSchedule> due(Instant now, int limit);

    /**
     * Takes the lease on one row, but only while it is still due and nobody holds an unexpired lease.
     *
     * @return true when this caller owns the row for the next lease window
     */
    boolean claim(TenantId tenant, UUID configId, Instant now, Instant leaseUntil, String owner);

    /** Records the next occurrence and releases the lease in one write. */
    void advance(TenantId tenant, UUID configId, Instant nextFireAt);
}
