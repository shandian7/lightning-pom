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
package com.lightningpom.observability.infra.jdbc.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.observability.core.alert.AlertState;
import com.lightningpom.observability.core.alert.AlertStateValue;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.alert.JdbcAlertChannelStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAlertStateStoreTest {

    private static final Instant AT = Instant.parse("2026-11-16T18:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void statesRoundTripAndEventsAreReadNewestFirst(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("states.db"))) {
            JdbcAlertStateStore store = new JdbcAlertStateStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            AlertRule rule = rule(fixture);
            AlertState state = new AlertState(
                    TENANT, rule.id(), "agent-1", AlertStateValue.FIRING, AT, "15", "10", false, AT, "instance-1", 0);
            store.upsert(state);
            store.upsert(new AlertState(
                    TENANT,
                    rule.id(),
                    "agent-1",
                    AlertStateValue.FIRING,
                    AT,
                    "16",
                    "10",
                    false,
                    AT.plusSeconds(30),
                    "instance-1",
                    1));

            List<AlertState> rows = store.list(TENANT, rule.id());
            assertEquals(1, rows.size());
            assertEquals("16", rows.getFirst().lastValue());
            assertEquals(1, rows.getFirst().consecutiveClean());
            assertEquals(1, rows.size());

            AlertEvent first = event(rule, AlertEventState.FIRING, AT);
            AlertEvent second = event(rule, AlertEventState.RESOLVED, AT.plusSeconds(60));
            store.append(first);
            store.append(second);
            var page = store.pageEvents(TENANT, rule.id(), PageRequest.of(1, 20));
            assertEquals(2, page.total());
            assertEquals(second.id(), page.records().getFirst().id());
            assertEquals(
                    0,
                    store.pageEvents(TENANT, UUID.randomUUID(), PageRequest.of(1, 20))
                            .total());

            store.delete(TENANT, rule.id(), "agent-1");
            assertTrue(store.list(TENANT, rule.id()).isEmpty());
        }
    }

    @Test
    void theLeaseIsExclusiveUntilItExpires(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lease.db"))) {
            JdbcAlertLeaseStore leases = new JdbcAlertLeaseStore(fixture.jdbc());
            rule(fixture);

            assertEquals(List.of(TENANT), leases.due(AT, 10));
            assertTrue(leases.claim(TENANT, "owner-1", AT, AT.plusSeconds(120)));
            assertFalse(leases.claim(TENANT, "owner-2", AT.plusSeconds(1), AT.plusSeconds(121)));
            assertTrue(leases.due(AT.plusSeconds(1), 10).isEmpty());

            assertTrue(leases.claim(TENANT, "owner-2", AT.plusSeconds(121), AT.plusSeconds(241)));
            leases.finish(TENANT, "owner-2", AT.plusSeconds(130));
            assertEquals(List.of(TENANT), leases.due(AT.plusSeconds(140), 10));
        }
    }

    private static AlertEvent event(AlertRule rule, AlertEventState state, Instant at) {
        return new AlertEvent(
                UUID.randomUUID(), TENANT, rule.id(), "agent-1", state, "15", "10", false, at, "instance-1");
    }

    private static AlertRule rule(SqliteFixture fixture) {
        UUID channelId = UUID.randomUUID();
        new JdbcAlertChannelStore(fixture.jdbc())
                .create(new AlertChannel(
                        channelId,
                        TENANT,
                        "ops-" + channelId,
                        AlertChannelKind.WEBHOOK,
                        AlertChannelProvider.GENERIC,
                        "hooks.example.com",
                        new SealedSecret("sealed", 1),
                        true,
                        "operator",
                        AT,
                        "operator",
                        AT));
        AlertRule rule = new AlertRule(
                UUID.randomUUID(),
                TENANT,
                "agents-" + channelId,
                AlertRuleType.AGENT_STALE,
                AlertSeverity.WARNING,
                true,
                new AlertRuleParams.AgentStale(10),
                60,
                2,
                true,
                null,
                List.of(UUID.randomUUID()),
                List.of(channelId),
                "operator",
                AT,
                "operator",
                AT);
        new JdbcAlertRuleStore(fixture.jdbc()).create(rule);
        return rule;
    }
}
