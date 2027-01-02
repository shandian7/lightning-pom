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
package com.lightningpom.platform.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The migration scripts are the one place where dialects legitimately differ, and the one place they
 * must not. Compared file by file, so a table added to one vendor without the other fails the build.
 */
class SchemaParityTest {

    /**
     * The two dialect directories, listed from the classpath. This used to be a hand-copied list of file
     * names, which meant the guard could not see a migration nobody remembered to add to the list: a V11 pair
     * differing between dialects stayed green here while failing to run anywhere else.
     */
    private static final String SQLITE = "sqlite";

    private static final String MYSQL = "mysql";

    /**
     * The third dialect. Its file set is deliberately not compared against the other two: PostgreSQL
     * ships one terminal-state baseline instead of the 146-step history, so only the
     * schema each engine ends up owning is held equal.
     */
    private static final String POSTGRESQL = "postgresql";

    /** A floor, not a constant to match: an empty listing must report a broken scan, not an empty duty. */
    private static final int MIGRATIONS_FLOOR = 10;

    private static final Pattern TABLE =
            Pattern.compile("CREATE TABLE [\"`]?(\\w+)[\"`]? \\((.*?)\\n\\)", Pattern.DOTALL);
    /**
     * A column line is anchored on the type keyword rather than the indent alone: constraint bodies wrap
     * onto continuation lines, and an indent-only pattern would read a wrapped {@code REFERENCES} as a
     * column of the table.
     */
    private static final Pattern COLUMN = Pattern.compile(
            "^[ ]+[\"`]?([A-Za-z_][A-Za-z0-9_]*)[\"`]?[ ]+(?:character(?:\\s+varying)?|varchar|char|text|longtext|mediumtext|bigint|integer|int"
                    + "|smallint|tinyint(?:\\(\\d+\\))?|boolean|double(?: precision)?|real|datetime|timestamp"
                    + "|numeric|decimal|bytea|blob|jsonb?|date|time|vector(?:\\(\\d+\\))?)\\b",
            Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);

    private static final Set<String> CONSTRAINT_KEYWORDS =
            Set.of("PRIMARY", "UNIQUE", "KEY", "CONSTRAINT", "FOREIGN", "INDEX", "CREATE", "ALTER");

    /**
     * A column added by an ALTER belongs to its table's cumulative shape. Without this the parity claim would
     * compare V6's twelve columns against a later rebuild's fourteen and report a difference that is the scan's.
     */
    private static final Pattern ALTER_ADD_COLUMN = Pattern.compile("ALTER TABLE (\\w+)\\s+ADD COLUMN\\s+(\\w+)");

    private static final Pattern ADD_COLUMN = Pattern.compile("ADD COLUMN\\s+(\\w+)");

    private static final Pattern ALTER_DROP_COLUMN = Pattern.compile("ALTER TABLE (\\w+)\\s+DROP COLUMN\\s+(\\w+)");

    private static final Pattern DROP_TABLE = Pattern.compile("DROP TABLE (?:IF EXISTS )?(\\w+)");
    private static final Pattern RENAME_TABLE = Pattern.compile("ALTER TABLE (\\w+) RENAME TO (\\w+)");

    @Test
    void bothDialectsShipTheSameMigrationFiles() throws IOException {
        assertEquals(
                migrations(SQLITE),
                migrations(MYSQL),
                "a migration exists in one dialect only - the two engines would then diverge at first boot");
    }

    /**
     * V131 is the one place the two dialects' size checks differ on purpose: MySQL counts bytes with
     * {@code octet_length} while SQLite counts characters with {@code length}. The authoritative byte budget
     * is enforced in core (PipelineGraphValidator / PipelineParameterResolver measure UTF-8 bytes); the CHECK
     * is a storage-level backstop, and SQLite's character count is the looser one - it can never admit more
     * than the core already allowed. Rewriting a published V131 to close this gap would change its Flyway
     * checksum and break every deployment that has already applied it, so the difference is accepted and
     * pinned here. This test fails if the difference spreads to another constraint or flips direction.
     */
    @Test
    void theOnlyAcceptedLengthDifferenceIsV131JsonChecksAndStaysLooseOnSqlite() throws IOException {
        String sqliteV131 = sqlOf(SQLITE + "/V131__pipeline_revisions_simulation.sql");
        String mysqlV131 = sqlOf(MYSQL + "/V131__pipeline_revisions_simulation.sql");

        assertEquals(
                3,
                countOccurrences(mysqlV131, "octet_length("),
                "V131 MySQL should name exactly the three JSON byte-size checks");
        assertEquals(
                3,
                countOccurrences(sqliteV131, "CHECK (length("),
                "V131 SQLite should name exactly the three matching character-size checks");
        for (String column : new String[] {"definition_json", "request_json", "result_json"}) {
            assertTrue(
                    mysqlV131.contains("octet_length(" + column + ")"), "MySQL V131 lost the byte check on " + column);
            assertTrue(
                    sqliteV131.contains("length(" + column + ")"), "SQLite V131 lost the character check on " + column);
        }
        assertTrue(
                !sqliteV131.contains("octet_length("),
                "SQLite has no octet_length; a runtime CHECK would fail to create the table");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    @Test
    void everyMigrationFileDeclaresTheSameTablesAndColumnsInBothDialects() throws IOException {
        for (String migration : migrations(SQLITE)) {
            Map<String, Set<String>> sqlite = read(SQLITE + "/" + migration);
            Map<String, Set<String>> mysql = read(MYSQL + "/" + migration);
            if (!sqlite.keySet().equals(mysql.keySet())) {
                // One dialect re-declares a table here and the other does not. That is the shape SQLite forces
                // when a constraint has to be added (V11) and the shape V43 has too: SQLite rebuilds
                // audit_event to attach the foreign key while MySQL only creates audit_action. The per-file
                // reading cannot judge the table sets then, but it still owns the columns of every table both
                // files declare; the claim below owns the set each engine ends up with.
                for (String table : sqlite.keySet()) {
                    if (mysql.containsKey(table)) {
                        assertEquals(
                                sqlite.get(table), mysql.get(table), "columns of " + table + " differ in " + migration);
                    }
                }
                continue;
            }
            assertEquals(sqlite.keySet(), mysql.keySet(), "table sets differ in " + migration);
            for (String table : sqlite.keySet()) {
                assertEquals(sqlite.get(table), mysql.get(table), "columns of " + table + " differ in " + migration);
            }
        }
    }

    /**
     * The parity that has to hold when the files are done: the same tables, with the same columns, on both
     * engines. A column added by an ALTER in one file is credited to its table - without that, V6's twelve
     * columns would be compared against V11's fourteen and the mismatch would be this scan's blind spot
     * rather than the schema's.
     */
    @Test
    void theTwoDialectsEndUpOwningTheSameTablesAndColumns() throws IOException {
        Map<String, Set<String>> sqlite = cumulative(SQLITE);
        Map<String, Set<String>> mysql = cumulative(MYSQL);
        assertEquals(
                mysql.keySet(),
                sqlite.keySet(),
                "the tables the two engines end up owning differ: sqlite "
                        + "arrives at " + sqlite.keySet() + " while mysql arrives at " + mysql.keySet()
                        + " - a re-declaration that renames is folded onto its target here, so a name surviving in"
                        + " one list only means a table one engine never builds");
        for (String table : sqlite.keySet()) {
            Set<String> mysqlColumns = new LinkedHashSet<>(mysql.get(table));
            if ("agent".equals(table)) {
                // V114 uses generated columns on MySQL and expression/partial indexes on SQLite. The generated
                // values are derived from columns both engines own, so they are not independent schema state.
                mysqlColumns.remove("active_public_key");
                mysqlColumns.remove("active_name");
            }
            assertEquals(
                    mysqlColumns,
                    sqlite.get(table),
                    "both engines build " + table
                            + " but not with the same columns: sqlite has " + sqlite.get(table) + ", mysql has "
                            + mysql.get(table));
        }
    }

    @Test
    void postgresqlEndsUpOwningTheSameSchemaAsMysql() throws IOException {
        Map<String, Set<String>> mysql = cumulative(MYSQL);
        Map<String, Set<String>> postgres = cumulative(POSTGRESQL);
        assertEquals(
                mysql.keySet(),
                postgres.keySet(),
                "the tables mysql and postgresql end up owning differ: mysql arrives at " + mysql.keySet()
                        + " while postgresql arrives at " + postgres.keySet());
        for (String table : mysql.keySet()) {
            assertEquals(
                    mysql.get(table),
                    postgres.get(table),
                    "mysql and postgresql build " + table + " with different columns");
        }
    }

    @Test
    void theMigrationsTogetherCoverTheExpectedTables() throws IOException {
        assertEquals(
                Set.of(
                        "tenant",
                        "enrollment_code",
                        "audit_event",
                        "audit_outbox",
                        "audit_read_event",
                        "saga_step",
                        "agent",
                        "agent_label",
                        "agent_upgrade",
                        "agent_session_task",
                        "upgrade_job",
                        "alert_channel",
                        "alert_rule",
                        "alert_rule_owner",
                        "alert_rule_channel",
                        "alert_state",
                        "alert_event",
                        "alert_eval_lease",
                        "alert_delivery",
                        "ip_geo_dataset",
                        "monitor_item",
                        "monitor_item_channel",
                        "monitor_check",
                        "monitor_notification",
                        "system_backup",
                        "system_config",
                        "system_certificate",
                        "command_batch",
                        "command_batch_target",
                        "app_user",
                        "app_membership",
                        "app_user_oidc",
                        "login_failure",
                        "login_throttle_state",
                        "chain_head",
                        "file_transfer",
                        "command_abort",
                        "command_run",
                        "command_running",
                        "asset",
                        "terminal_ticket",
                        "script",
                        "script_run",
                        "operator_session",
                        "app_user_mfa",
                        "account_invitation",
                        "docker_registry",
                        "mcp_client",
                        "kb_dataset",
                        "kb_document",
                        "kb_chunk",
                        "ai_provider",
                        "ai_model",
                        "ai_provider_credential",
                        "ai_tenant_model",
                        "git_repository",
                        "build_config",
                        "build_run",
                        "build_release",
                        "build_release_batch",
                        "build_release_step",
                        "build_release_file",
                        "build_release_rollback",
                        "build_release_rollback_target",
                        "agent_metric_sample",
                        "agent_metric_rollup",
                        "agent_metric_cleanup",
                        "service_definition",
                        "service_runtime",
                        "script_trigger",
                        "tenant_variable",
                        "build_hook",
                        "build_hook_request",
                        "build_trigger",
                        "build_schedule",
                        "audit_action",
                        "SPRING_SESSION",
                        "SPRING_SESSION_ATTRIBUTES",
                        "platform_role_template",
                        "platform_role_template_action",
                        "menu_item",
                        "tenant_role",
                        "tenant_role_action",
                        "tenant_role_menu",
                        "tenant_role_scope",
                        "tenant_role_scope_resource",
                        "member_role",
                        "platform_admin",
                        "platform_admin_guard",
                        "credential_rotation_guard",
                        "mcp_confirmation",
                        "mcp_server",
                        "mcp_server_tool",
                        "tenant_member_rbac",
                        "tenant_status",
                        "tenant_rbac_lock",
                        "pipeline_definition",
                        "pipeline_stage_definition",
                        "pipeline_run",
                        "pipeline_stage_run",
                        "pipeline_artifact_index",
                        "pipeline_notification_delivery",
                        "pipeline_stage_log_chunk",
                        "pipeline_trigger",
                        "pipeline_trigger_request",
                        "pipeline_approval",
                        "pipeline_stage_upstream_artifact",
                        "pipeline_template",
                        "pipeline_chain_trigger",
                        "pipeline_chain_event",
                        "pipeline_grant",
                        "cross_tenant_invite",
                        "pipeline_template_share",
                        "pipeline_queue_item",
                        "pipeline_resource_lock",
                        "pipeline_concurrency_policy",
                        "pipeline_subrun_event",
                        "pipeline_cross_tenant_run_link",
                        "pipeline_cross_tenant_artifact_link",
                        "pipeline_approval_vote",
                        "pipeline_definition_revision",
                        "pipeline_simulation",
                        "pipeline_stage_retry_request"),
                cumulative(SQLITE).keySet());
        assertTrue(
                cumulative(SQLITE).get("file_transfer").contains("progress_at_epoch_millis"),
                "the cumulative read lost a column an ALTER added, so the parity test above is comparing"
                        + " twelve columns against fourteen again");
        assertTrue(read(SQLITE + "/V2__agent.sql").get("agent").contains("public_key"));
    }

    /**
     * What one dialect owns after every file has been applied: every CREATE TABLE body, plus the columns an
     * ALTER ADD COLUMN gave to a table declared earlier. A migration that re-declares a table under the same
     * name it always had (V11 on SQLite) simply restates it; the name set is what both engines have to agree on,
     * and the rebuild keeps it the same by construction rather than by this scan forgiving a difference.
     */
    private Map<String, Set<String>> cumulative(String dialect) throws IOException {
        Map<String, Set<String>> out = new TreeMap<>();
        for (String file : migrations(dialect)) {
            String sql = sqlOf(dialect + "/" + file).replaceAll("(?m)^\\s*--.*$", "");
            // In statement order: a rebuild renames the old table, creates the new one, copies, then drops
            // the old one. Reading all CREATEs first would put the drop before the rename and leave the
            // temporary name behind.
            for (String statement : sql.split(";")) {
                Matcher table = TABLE.matcher(statement);
                if (table.find()) {
                    out.put(table.group(1), columns(table.group(2)));
                    continue;
                }
                Matcher dropped = DROP_TABLE.matcher(statement);
                if (dropped.find()) {
                    out.remove(dropped.group(1));
                    continue;
                }
                Matcher renamed = RENAME_TABLE.matcher(statement);
                if (renamed.find()) {
                    Set<String> moved = out.remove(renamed.group(1));
                    if (moved != null) {
                        out.put(renamed.group(2), moved);
                    }
                    continue;
                }
                Matcher droppedColumn = ALTER_DROP_COLUMN.matcher(statement);
                if (droppedColumn.find()) {
                    out.computeIfAbsent(droppedColumn.group(1), _ -> new LinkedHashSet<>())
                            .remove(droppedColumn.group(2));
                    continue;
                }
                Matcher added = ALTER_ADD_COLUMN.matcher(statement);
                if (added.find()) {
                    Set<String> tableColumns = out.computeIfAbsent(added.group(1), key -> new LinkedHashSet<>());
                    Matcher columns = ADD_COLUMN.matcher(statement);
                    while (columns.find()) {
                        tableColumns.add(columns.group(1));
                    }
                }
            }
        }
        return out;
    }

    @Test
    void theScanSeesTheWholeMigrationSet() throws IOException {
        List<String> found = migrations(SQLITE);
        System.out.println("[schema-parity] migrations=" + found.size() + " first=" + found.getFirst() + " last="
                + found.getLast());
        assertTrue(
                found.size() >= MIGRATIONS_FLOOR,
                "the listing found " + found.size()
                        + " migrations on the classpath, below the floor of " + MIGRATIONS_FLOOR
                        + " - the scan is broken, not the schema");
    }

    /** The .sql files of one dialect, in version order, read from where Flyway will read them. */
    private List<String> migrations(String dialect) throws IOException {
        var dir = getClass().getClassLoader().getResource("db/migration/" + dialect);
        assertNotNull(dir, "no db/migration/" + dialect + " on the classpath");
        try (var files = Files.list(Path.of(dir.toURI()))) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .sorted(Comparator.comparingInt(SchemaParityTest::versionOf))
                    .toList();
        } catch (URISyntaxException impossible) {
            throw new IOException("cannot list db/migration/" + dialect, impossible);
        }
    }

    private static int versionOf(String name) {
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    /** The raw text of one migration file, for the statements that are not CREATE TABLE bodies. */
    private String sqlOf(String resource) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("db/migration/" + resource)) {
            assertNotNull(in, "missing classpath resource " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("${quote}", "");
        }
    }

    private static Set<String> columns(String body) {
        Set<String> columns = new LinkedHashSet<>();
        Matcher column = COLUMN.matcher(body);
        while (column.find()) {
            if (!CONSTRAINT_KEYWORDS.contains(column.group(1).toUpperCase())) {
                columns.add(column.group(1));
            }
        }
        return columns;
    }

    private Map<String, Set<String>> read(String resource) throws IOException {
        String path = "db/migration/" + resource;
        Map<String, Set<String>> tables = new TreeMap<>();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "missing classpath resource " + path);
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("${quote}", "")
                    .replaceAll("(?m)^\\s*--.*$", "");

            Matcher table = TABLE.matcher(sql);
            while (table.find()) {
                Set<String> columns = new LinkedHashSet<>();
                Matcher column = COLUMN.matcher(table.group(2));
                while (column.find()) {
                    if (!CONSTRAINT_KEYWORDS.contains(column.group(1).toUpperCase())) {
                        columns.add(column.group(1));
                    }
                }
                tables.put(table.group(1), columns);
            }
        }
        return tables;
    }
}
