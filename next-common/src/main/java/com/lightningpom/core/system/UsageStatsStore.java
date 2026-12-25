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
package com.lightningpom.core.system;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;

/**
 * The tenant's usage picture, read from the event rows the platform already keeps.
 *
 * <p>Deliberately not a counter table: a materialised usage row would be a second truth about the same builds
 * and transfers. Every method here is scoped to the caller's tenant, and the window is the one asked for.
 */
public interface UsageStatsStore {

    UsageCounts counts(TenantId tenant);

    /** When each build was requested, at or after {@code from}. */
    List<Instant> buildsRequestedSince(TenantId tenant, Instant from);

    /** When each transfer was opened, at or after {@code from}. */
    List<Instant> transfersOpenedSince(TenantId tenant, Instant from);

    /** When each alert was evaluated, at or after {@code from}. */
    List<Instant> alertsEvaluatedSince(TenantId tenant, Instant from);

    /** The rows that exist now: live machines, scripts, builds, transfers and alert rules. */
    record UsageCounts(long agents, long scripts, long builds, long transfers, long alerts) {}
}
