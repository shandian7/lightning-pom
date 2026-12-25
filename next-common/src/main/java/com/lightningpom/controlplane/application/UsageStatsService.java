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
package com.lightningpom.controlplane.application;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.system.UsageStatsStore;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The tenant's usage picture: current rows plus a daily count of the three event streams the console
 * already records. It is a read-time aggregation over the event tables, not a second counter table: a
 * materialised usage row would be a second truth about the same builds and transfers, and the read is bounded
 * to the window the operator asked for.
 */
public final class UsageStatsService {

    private final UsageStatsStore store;

    public UsageStatsService(UsageStatsStore store) {
        this.store = store;
    }

    public UsageView read(Principal caller, TenantId tenant, int days, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.READ_AGENTS, tenant);
        int window = Math.clamp(days, 1, 90);
        Instant from = now.atZone(ZoneOffset.UTC)
                .toLocalDate()
                .minusDays(window - 1L)
                .atStartOfDay()
                .toInstant(ZoneOffset.UTC);
        Map<LocalDate, long[]> timeline = new LinkedHashMap<>();
        for (int index = 0; index < window; index++) {
            timeline.put(now.atZone(ZoneOffset.UTC).toLocalDate().minusDays(window - 1L - index), new long[3]);
        }
        bucket(timeline, store.buildsRequestedSince(tenant, from), 0);
        bucket(timeline, store.transfersOpenedSince(tenant, from), 1);
        bucket(timeline, store.alertsEvaluatedSince(tenant, from), 2);
        List<DayView> daysOut = timeline.entrySet().stream()
                .map(entry -> new DayView(
                        entry.getKey().toString(), entry.getValue()[0], entry.getValue()[1], entry.getValue()[2]))
                .toList();
        UsageStatsStore.UsageCounts counts = store.counts(tenant);
        return new UsageView(
                new CurrentView(
                        counts.agents(), counts.scripts(), counts.builds(), counts.transfers(), counts.alerts()),
                daysOut);
    }

    private static void bucket(Map<LocalDate, long[]> timeline, List<Instant> events, int slot) {
        for (Instant at : events) {
            long[] row = timeline.get(at.atZone(ZoneOffset.UTC).toLocalDate());
            if (row != null) {
                row[slot]++;
            }
        }
    }

    public record UsageView(CurrentView current, List<DayView> timeline) {}

    public record CurrentView(long agents, long scripts, long builds, long transfers, long alerts) {}

    public record DayView(String day, long builds, long transfers, long alerts) {}
}
