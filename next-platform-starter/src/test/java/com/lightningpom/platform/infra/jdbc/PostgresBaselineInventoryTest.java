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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * What the PostgreSQL baseline has to keep true that {@code SchemaParityTest} and the per-file MySQL
 * histories do not reach.
 *
 * <p>The other dialect inventories ({@code BoundedColumnInventoryTest}, {@code RowTextWidthInventoryTest},
 * {@code ConstraintIndexInventoryTest}) parse the step-by-step migration history of MySQL and SQLite. The
 * PostgreSQL dialect deliberately ships one terminal-state baseline instead, so those
 * scanners do not apply to it and this class carries the equivalent claims for its own shape: no MySQL
 * spelling survived the translation, every table still declares a key, the set of unbounded text columns
 * is exactly the one MySQL declared unbounded, and the seed rows the other dialects insert across their
 * history are all present in one file.
 */
class PostgresBaselineInventoryTest {

    private static final String BASELINE = "db/migration/postgresql/V1__baseline_platform_schema.sql";

    private static final Pattern BLOCK = Pattern.compile("CREATE TABLE (\\w+) \\((.*?)\\n\\)", Pattern.DOTALL);

    /** The columns MySQL lets grow without limit; on PostgreSQL they are {@code text}. */
    private static final Pattern MYSQL_UNBOUNDED =
            Pattern.compile("^[ ]{4}(\\w+) +(?:LONG|MEDIUM)?TEXT\\b", Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);

    /** Later slices add columns through ALTER TABLE, where the name is not at the line start. */
    private static final Pattern MYSQL_ADDED_UNBOUNDED =
            Pattern.compile("ADD COLUMN (\\w+) +(?:LONG|MEDIUM)?TEXT\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern PG_TEXT = Pattern.compile("^ {2}(\\w+) +text\\b", Pattern.MULTILINE);

    private static final Pattern SEED_ROW = Pattern.compile(
            "^INSERT INTO (audit_action|menu_item|platform_role_template|platform_role_template_action"
                    + "|pipeline_concurrency_policy|platform_admin_guard|credential_rotation_guard"
                    + "|agent_metric_cleanup) \\(",
            Pattern.MULTILINE);

    /**
     * Counts measured from the migrated MySQL schema; the baseline ships the same rows. The two single-row
     * guards are easy to lose in translation - the metric cleanup one is a lease nobody can ever claim if
     * its row is missing, which leaves an installation's raw samples and rollups to grow without bound.
     */
    private static final Map<String, Integer> EXPECTED_SEEDS = Map.of(
            "audit_action", 195,
            "menu_item", 49,
            "platform_role_template", 3,
            "platform_role_template_action", 75,
            "pipeline_concurrency_policy", 1,
            "platform_admin_guard", 1,
            "credential_rotation_guard", 1,
            "agent_metric_cleanup", 1);

    @Test
    void noMysqlSpellingSurvivedTheTranslation() throws IOException {
        String sql = postgresSchema();
        List<String> survivors =
                List.of("`", "ENGINE=", "AUTO_INCREMENT", "TINYINT", "_utf8mb4", "CHARACTER SET").stream()
                        .filter(sql::contains)
                        .toList();
        assertTrue(
                survivors.isEmpty(),
                "the postgresql baseline still carries MySQL syntax (" + survivors + "), which PostgreSQL "
                        + "would either reject or silently misread");
    }

    @Test
    void everyTableDeclaresAPrimaryKeyAndTheSchemaIsTheWholeSurface() throws IOException {
        Matcher blocks = BLOCK.matcher(postgresSchema());
        int seen = 0;
        while (blocks.find()) {
            seen++;
            assertTrue(
                    blocks.group(2).contains("PRIMARY KEY"),
                    blocks.group(1) + " declares no primary key in the postgresql baseline");
        }
        assertTrue(seen >= 95, "only " + seen + " tables parsed - the scan is broken, not the schema");
    }

    /**
     * An unbounded column is a claim that the code clips what it writes. MySQL's history declares which
     * columns those are; PostgreSQL must agree exactly, or a write that MySQL would have refused (strict
     * mode) becomes one PostgreSQL stores at any length.
     */
    @Test
    void theUnboundedTextColumnsAreExactlyTheOnesMysqlDeclared() throws IOException {
        Set<String> mysqlUnbounded = new TreeSet<>();
        for (String migration : migrations("mysql")) {
            String sql = resource("db/migration/mysql/" + migration);
            Matcher columns = MYSQL_UNBOUNDED.matcher(sql);
            while (columns.find()) {
                mysqlUnbounded.add(columns.group(1));
            }
            Matcher added = MYSQL_ADDED_UNBOUNDED.matcher(sql);
            while (added.find()) {
                mysqlUnbounded.add(added.group(1));
            }
        }
        // The embedding column is the one intentional type divergence: PostgreSQL owns vector(256), a bounded
        // pgvector type, while MySQL stores the same 256 floats as JSON text. The parity claim is about text
        // columns both engines store unbounded, not about a dialect capability.
        mysqlUnbounded.remove("embedding");
        Set<String> postgresText = new TreeSet<>();
        Matcher blocks = BLOCK.matcher(postgresSchema());
        while (blocks.find()) {
            Matcher columns = PG_TEXT.matcher(blocks.group(2));
            while (columns.find()) {
                postgresText.add(columns.group(1));
            }
        }
        assertEquals(mysqlUnbounded, postgresText, "the unbounded text columns drifted between the dialects");
    }

    /** The other dialects spread these rows over their history; here they are one file's worth of INSERTs. */
    @Test
    void theSeedRowsCrossEveryDialectAreAllPresent() throws IOException {
        Map<String, Integer> counted = new LinkedHashMap<>();
        Matcher inserts = SEED_ROW.matcher(postgresSchema());
        while (inserts.find()) {
            counted.merge(inserts.group(1), 1, Integer::sum);
        }
        assertEquals(EXPECTED_SEEDS, counted, "a seed table the other dialects ship is missing or duplicated");
    }

    /** Every PostgreSQL migration, concatenated: V1 is the released baseline and V2 is the first increment. */
    private static String postgresSchema() throws IOException {
        StringBuilder out = new StringBuilder();
        for (String migration : migrations("postgresql")) {
            out.append(resource("db/migration/postgresql/" + migration)).append('\n');
        }
        return out.toString();
    }

    private static List<String> migrations(String dialect) throws IOException {
        var dir = PostgresBaselineInventoryTest.class.getClassLoader().getResource("db/migration/" + dialect);
        assertTrue(dir != null, "no db/migration/" + dialect + " on the classpath");
        try (Stream<Path> files = Files.list(Path.of(dir.toURI()))) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .sorted()
                    .toList();
        } catch (URISyntaxException impossible) {
            throw new IOException("cannot list db/migration/" + dialect, impossible);
        }
    }

    private static String resource(String path) throws IOException {
        try (InputStream in =
                PostgresBaselineInventoryTest.class.getClassLoader().getResourceAsStream(path)) {
            assertTrue(in != null, "missing classpath resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theBaselineStillReadsAsPlainPortableSql() throws IOException {
        // A guard on the guard: if someone re-runs the translator with quoting enabled, the class above
        // keeps passing on shape while Spring Session's uppercase names would freeze case-sensitively.
        assertFalse(resource(BASELINE).contains("\"SPRING_SESSION\""));
    }
}
