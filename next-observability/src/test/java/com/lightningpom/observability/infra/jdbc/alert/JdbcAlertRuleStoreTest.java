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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.alert.JdbcAlertChannelStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAlertRuleStoreTest {

    private static final Instant AT = Instant.parse("2026-11-16T15:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000c001");

    @Test
    void aRuleRoundTripsWithItsOwnersAndChannels(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            AlertChannel channel = channel(fixture);
            AlertRule rule = rule(channel.id());

            store.create(rule);
            AlertRule read = store.find(TENANT, rule.id()).orElseThrow();

            assertEquals("agents", read.name());
            assertEquals(AlertRuleType.AGENT_STALE, read.type());
            assertEquals(AlertSeverity.CRITICAL, read.severity());
            assertEquals(new AlertRuleParams.AgentStale(15), read.params());
            assertEquals(List.of(OWNER), read.ownerIds());
            assertEquals(List.of(channel.id()), read.channelIds());
            assertEquals(1, store.page(TENANT, PageRequest.of(1, 20)).total());
            assertTrue(store.referencedByRules(TENANT, channel.id()));
        }
    }

    @Test
    void aServiceFailedRuleRoundTripsWithAnEmptyParameterColumn(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            AlertChannel channel = channel(fixture);
            AlertRule rule = new AlertRule(
                    UUID.randomUUID(),
                    TENANT,
                    "services",
                    AlertRuleType.SERVICE_FAILED,
                    AlertSeverity.CRITICAL,
                    true,
                    new AlertRuleParams.ServiceFailed(),
                    60,
                    2,
                    true,
                    null,
                    List.of(OWNER),
                    List.of(channel.id()),
                    "operator",
                    AT,
                    "operator",
                    AT);

            store.create(rule);
            AlertRule read = store.find(TENANT, rule.id()).orElseThrow();

            assertEquals(AlertRuleType.SERVICE_FAILED, read.type());
            assertEquals(new AlertRuleParams.ServiceFailed(), read.params());
            assertEquals("", AlertRuleParamsCodec.encode(read.params()));
        }
    }

    @Test
    void aDuplicateNameIsRefusedByTheStoreAndAChannelCanBeChecked(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            AlertChannel channel = channel(fixture);
            store.create(rule(channel.id()));

            assertThrows(AlertRuleTakenException.class, () -> store.create(rule(channel.id())));
        }
    }

    /**
     * One row, every bucket, and the other tenant's rule is nowhere in it. The store is the only layer that can
     * prove the tenant predicate and the CASE buckets in the same statement; the use case above it only shapes
     * the answer.
     */
    @Test
    void theSummaryCountsEachBucketAndStaysInsideTheTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000ee"));
            store.create(rule(TENANT, "critical-enabled", AlertSeverity.CRITICAL, true));
            store.create(rule(TENANT, "info-disabled", AlertSeverity.INFO, false));
            store.create(rule(elsewhere, "warning-elsewhere", AlertSeverity.WARNING, true));

            assertEquals(new AlertRuleStore.Summary(2, 1, 1, 0, 1), store.summary(TENANT));
            assertEquals(new AlertRuleStore.Summary(1, 1, 0, 1, 0), store.summary(elsewhere));
        }
    }

    @Test
    void anEmptyTenantStillNamesEveryBucketAsZero(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());

            assertEquals(new AlertRuleStore.Summary(0, 0, 0, 0, 0), store.summary(TENANT));
        }
    }

    @Test
    void anUpdateReplacesBothLinksAndSilenceOnlyTouchesTheStamp(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            AlertChannel first = channel(fixture, "first");
            AlertChannel second = channel(fixture, "second");
            AlertRule rule = rule(first.id());
            store.create(rule);

            AlertRule updated = new AlertRule(
                    rule.id(),
                    TENANT,
                    "builds",
                    AlertRuleType.BUILD_FAILED,
                    AlertSeverity.INFO,
                    false,
                    new AlertRuleParams.BuildFailed(60, 3),
                    30,
                    3,
                    false,
                    null,
                    List.of(OWNER),
                    List.of(second.id()),
                    rule.createdBy(),
                    rule.createdAt(),
                    "operator-2",
                    AT.plusSeconds(5));
            store.update(updated);

            AlertRule read = store.find(TENANT, rule.id()).orElseThrow();
            assertEquals("builds", read.name());
            assertEquals(List.of(second.id()), read.channelIds());
            assertFalse(store.referencedByRules(TENANT, first.id()));
            assertTrue(store.referencedByRules(TENANT, second.id()));

            store.silence(TENANT, rule.id(), AT.plusSeconds(600), "operator-2", AT.plusSeconds(10));
            assertEquals(
                    AT.plusSeconds(600),
                    store.find(TENANT, rule.id()).orElseThrow().silentUntil());
            store.silence(TENANT, rule.id(), null, "operator-2", AT.plusSeconds(11));
            assertEquals(null, store.find(TENANT, rule.id()).orElseThrow().silentUntil());

            assertTrue(store.delete(TENANT, rule.id()));
            assertTrue(store.find(TENANT, rule.id()).isEmpty());
        }
    }

    @Test
    void aStaleSnapshotRefusesToUpdateOrSilence(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rules.db"))) {
            JdbcAlertRuleStore store = new JdbcAlertRuleStore(fixture.jdbc());
            AlertChannel channel = channel(fixture);
            AlertRule rule = rule(channel.id());
            store.create(rule);

            assertFalse(store.updateIfUnchanged(rule, AT.minusSeconds(1)));
            assertFalse(store.silenceIfUnchanged(
                    TENANT, rule.id(), AT.plusSeconds(600), "operator-2", AT.plusSeconds(10), AT.minusSeconds(1)));
            assertEquals(AT, store.find(TENANT, rule.id()).orElseThrow().updatedAt());
            assertNull(store.find(TENANT, rule.id()).orElseThrow().silentUntil());

            assertEquals(
                    List.of(rule.id()),
                    store.listEnabled(TENANT).stream().map(AlertRule::id).toList());
            assertTrue(store.updateIfUnchanged(rule, AT));
            assertEquals("agents", store.find(TENANT, rule.id()).orElseThrow().name());
        }
    }

    private static AlertChannel channel(SqliteFixture fixture) {
        return channel(fixture, "ops");
    }

    private static AlertChannel channel(SqliteFixture fixture, String name) {
        AlertChannel channel = new AlertChannel(
                UUID.randomUUID(),
                TENANT,
                name,
                AlertChannelKind.WEBHOOK,
                AlertChannelProvider.GENERIC,
                "hooks.example.com",
                new SealedSecret("sealed-" + name, 1),
                true,
                "operator",
                AT,
                "operator",
                AT);
        new JdbcAlertChannelStore(fixture.jdbc()).create(channel);
        return channel;
    }

    private static AlertRule rule(UUID channelId) {
        return new AlertRule(
                UUID.randomUUID(),
                TENANT,
                "agents",
                AlertRuleType.AGENT_STALE,
                AlertSeverity.CRITICAL,
                true,
                new AlertRuleParams.AgentStale(15),
                60,
                2,
                true,
                null,
                List.of(OWNER),
                List.of(channelId),
                "operator",
                AT,
                "operator",
                AT);
    }

    private static AlertRule rule(TenantId tenant, String name, AlertSeverity severity, boolean enabled) {
        return new AlertRule(
                UUID.randomUUID(),
                tenant,
                name,
                AlertRuleType.AGENT_STALE,
                severity,
                enabled,
                new AlertRuleParams.AgentStale(15),
                60,
                2,
                true,
                null,
                List.of(),
                List.of(),
                "operator",
                AT,
                "operator",
                AT);
    }
}
