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
package com.lightningpom.platform.infra.jdbc.system;

import static com.lightningpom.core.system.UsageStatsStore.UsageCounts;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.TenantId;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcUsageStatsStoreTest {

    private static final TenantId OWNER = new TenantId(UUID.fromString("11111111-1111-1111-1111-111111111111"));
    private static final TenantId OTHER = new TenantId(UUID.fromString("22222222-2222-2222-2222-222222222222"));
    private static final Instant OLD = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant RECENT = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void theCountsAndTheWindowsAreTheCallersOwnRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("usage.db"))) {
            seed(fixture, OWNER);
            seed(fixture, OTHER);

            JdbcUsageStatsStore store = new JdbcUsageStatsStore(fixture.jdbc());

            UsageCounts own = store.counts(OWNER);
            assertEquals(1, own.agents(), "one live agent of this tenant; a revoked one and a runner are not machines");
            assertEquals(1, own.scripts());
            assertEquals(2, own.builds());
            assertEquals(2, own.transfers());
            assertEquals(1, own.alerts(), "alert rules, not alert events");

            UsageCounts other = store.counts(OTHER);
            assertEquals(1, other.agents());
            assertEquals(1, other.scripts());
            assertEquals(1, other.builds());
            assertEquals(1, other.transfers());
            assertEquals(1, other.alerts());

            assertEquals(
                    List.of(RECENT),
                    store.buildsRequestedSince(OWNER, RECENT),
                    "the window starts where the caller asked: an older build is history, not this week's");
            assertEquals(List.of(RECENT), store.transfersOpenedSince(OWNER, RECENT));
            assertEquals(List.of(RECENT), store.alertsEvaluatedSince(OWNER, RECENT));
            assertEquals(
                    List.of(),
                    store.buildsRequestedSince(OWNER, Instant.parse("2026-12-01T00:00:00Z")),
                    "a window with nothing in it is empty, not the newest row");
        }
    }

    /** One tenant's rows: the shape the usage view counts, and the other tenant's rows beside them. */
    private void seed(SqliteFixture fixture, TenantId tenant) {
        String id = tenant.value().toString();
        long base = tenant.equals(OWNER) ? 0L : 1000L;

        fixture.jdbc()
                .update(
                        "INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                                + " enrolled_at_epoch_millis, last_seen_at_epoch_millis, kind)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        UUID.randomUUID().toString(),
                        "machine-" + tenant.value(),
                        "key-" + tenant.value(),
                        "1.0.0",
                        base + 1,
                        base + 2,
                        "AGENT");
        fixture.jdbc()
                .update(
                        "INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                                + " enrolled_at_epoch_millis, last_seen_at_epoch_millis, revoked_at_epoch_millis, kind)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        UUID.randomUUID().toString(),
                        "revoked-" + tenant.value(),
                        "key-revoked-" + tenant.value(),
                        "1.0.0",
                        base + 1,
                        base + 2,
                        base + 3,
                        "AGENT");
        fixture.jdbc()
                .update(
                        "INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                                + " enrolled_at_epoch_millis, last_seen_at_epoch_millis, kind)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        UUID.randomUUID().toString(),
                        "runner-" + tenant.value(),
                        "key-runner-" + tenant.value(),
                        "1.0.0",
                        base + 1,
                        base + 2,
                        "RUNNER");

        fixture.jdbc()
                .update(
                        "INSERT INTO script (tenant_id, id, name, description, body, default_args,"
                                + " created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        UUID.randomUUID().toString(),
                        "script-" + tenant.value(),
                        "a script",
                        "echo hello",
                        "",
                        base + 1,
                        "admin",
                        base + 1,
                        "admin");

        String repositoryId = UUID.randomUUID().toString();
        fixture.jdbc()
                .update(
                        "INSERT INTO git_repository (tenant_id, id, url, username, secret_ciphertext, key_version,"
                                + " created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        repositoryId,
                        "https://example.invalid/" + tenant.value() + ".git",
                        "",
                        "E1:sealed",
                        1,
                        "admin",
                        base + 1);

        String configId = UUID.randomUUID().toString();
        fixture.jdbc()
                .update(
                        "INSERT INTO build_config (tenant_id, id, name, repository_id, branch, build_command,"
                                + " artifact_paths, retention_days, created_at_epoch_millis, created_by,"
                                + " updated_at_epoch_millis, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        configId,
                        "config-" + tenant.value(),
                        repositoryId,
                        "main",
                        "make build",
                        "dist/app.jar",
                        7,
                        base + 1,
                        "admin",
                        base + 1,
                        "admin");
        fixture.jdbc()
                .update(
                        "INSERT INTO build_run (tenant_id, id, config_id, build_no, status, runner_id,"
                                + " requested_by, requested_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        UUID.randomUUID().toString(),
                        configId,
                        1,
                        "SUCCEEDED",
                        UUID.randomUUID().toString(),
                        "admin",
                        OLD.toEpochMilli());
        if (tenant.equals(OWNER)) {
            fixture.jdbc()
                    .update(
                            "INSERT INTO build_run (tenant_id, id, config_id, build_no, status, runner_id,"
                                    + " requested_by, requested_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            id,
                            UUID.randomUUID().toString(),
                            configId,
                            2,
                            "SUCCEEDED",
                            UUID.randomUUID().toString(),
                            "admin",
                            RECENT.toEpochMilli());
        }

        fixture.jdbc()
                .update(
                        "INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction, path_digest,"
                                + " size_bytes, sha256, state, bytes_transferred, detail, opened_at_epoch_millis,"
                                + " updated_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        "transfer-" + tenant.value() + "-old",
                        id,
                        UUID.randomUUID().toString(),
                        "PUSH",
                        "digest-" + tenant.value(),
                        10L,
                        "c".repeat(64),
                        "COMPLETED",
                        10L,
                        "",
                        OLD.toEpochMilli(),
                        OLD.toEpochMilli());
        if (tenant.equals(OWNER)) {
            fixture.jdbc()
                    .update(
                            "INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction, path_digest,"
                                    + " size_bytes, sha256, state, bytes_transferred, detail,"
                                    + " opened_at_epoch_millis, updated_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            "transfer-" + tenant.value() + "-new",
                            id,
                            UUID.randomUUID().toString(),
                            "PUSH",
                            "digest-new-" + tenant.value(),
                            10L,
                            "d".repeat(64),
                            "COMPLETED",
                            10L,
                            "",
                            RECENT.toEpochMilli(),
                            RECENT.toEpochMilli());
        }

        String ruleId = UUID.randomUUID().toString();
        fixture.jdbc()
                .update(
                        "INSERT INTO alert_rule (tenant_id, id, name, rule_type, severity, enabled, params_json,"
                                + " repeat_minutes, resolve_after_clean, notify_on_resolve, created_by,"
                                + " created_at_epoch_millis, updated_by, updated_at_epoch_millis)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id,
                        ruleId,
                        "rule-" + tenant.value(),
                        "AGENT_STALE",
                        "WARNING",
                        true,
                        "{}",
                        5,
                        1,
                        true,
                        "admin",
                        base + 1,
                        "admin",
                        base + 1);
        fixture.jdbc()
                .update(
                        "INSERT INTO alert_event (id, tenant_id, rule_id, target_key, state, value, threshold,"
                                + " data_untrusted, evaluated_at_epoch_millis, evaluator_instance)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        UUID.randomUUID().toString(),
                        id,
                        ruleId,
                        "target-" + tenant.value(),
                        "FIRING",
                        "10",
                        "5",
                        false,
                        OLD.toEpochMilli(),
                        "instance-1");
        if (tenant.equals(OWNER)) {
            fixture.jdbc()
                    .update(
                            "INSERT INTO alert_event (id, tenant_id, rule_id, target_key, state, value, threshold,"
                                    + " data_untrusted, evaluated_at_epoch_millis, evaluator_instance)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            UUID.randomUUID().toString(),
                            id,
                            ruleId,
                            "target-" + tenant.value(),
                            "FIRING",
                            "10",
                            "5",
                            false,
                            RECENT.toEpochMilli(),
                            "instance-1");
        }
    }
}
