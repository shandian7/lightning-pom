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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The schema half of "an upgrade nobody notices": a migration that runs while the previous release is still
 * serving has to be one the previous release can live with.
 *
 * <p>Why this is a gate and not a checklist: Flyway migrations cannot be replayed or rolled back, so the only
 * thing that makes a cluster blue-green safe is that every migration the new release carries is <em>expand</em>
 * - adds a table, a column, an index, a nullable or defaulted shape - and never takes something the old
 * instances are still reading. Dropping a column is the contract half, and it ships one release later, after
 * nothing reads it. A release that skips that discipline does not fail loudly in review; it fails as a 500 on
 * whichever old instance still had the removed column in its query.
 *
 * <p>What this machine can and cannot prove. It proves the tree's migrations are classified, that both dialects
 * carry the same names, and that anything destructive past the reviewed line is registered with the release
 * that expanded it first. It does not prove a migration is <em>semantically</em> compatible - a new NOT NULL
 * column with a default is fine for an old reader and a type change is not, and no grammar settles that. The
 * register's note column is where that judgement is written down, and it is a person's, not this test's.
 *
 * <p>Two boundaries, stated rather than implied. Data deletion (a seed row removed, a menu entry retired) is
 * not schema and is not judged here - it is irreversible in the same way, but an old instance does not crash on
 * it. And the single-node SQLite form never claims zero downtime at all: its rebuild pattern renames a table
 * and drops the pre-image inside one migration, which is atomic for one writer and irrelevant for blue-green
 * because there is no second instance to be incompatible with. SQLite's destructiveness is therefore counted,
 * not blocked; MySQL's is what the register has to answer for, and a pair is registered as a pair because the
 * two dialects ship together.
 */
class ExpandContractMigrationTest {

    /** Migrations reviewed under this rule when it landed: V1 through V106, in both dialects. */
    private static final int REVIEWED_THROUGH = 106;

    /** Migration files per dialect on the tree this rule landed on: 106. A scan this small is the wrong scan. */
    private static final int FILES_PER_DIALECT_FLOOR = 106;

    /**
     * Files below the reviewed line whose statements this grammar must still find: 28 in sqlite (table rebuilds
     * and one dropped index) and 2 in mysql (a dropped index, and one ALTER ... MODIFY whose statement spans
     * lines). This is the test's own witness - if the grammar rots, these counts drop and the rule would
     * otherwise pass over an empty scan. The mysql number is the second one a line-based grep never saw.
     */
    private static final Map<String, Integer> HISTORIC_DESTRUCTIVE_FLOOR = Map.of("sqlite", 28, "mysql", 2);

    private static final Pattern NAME = Pattern.compile("V(\\d+)__([A-Za-z0-9_]+)\\.sql");

    /** The first SQLite/MySQL slice the PostgreSQL tree carries as an increment rather than in its terminal baseline. */
    private static final int POSTGRESQL_PARITY_FLOOR = 150;

    /**
     * The statements that make old instances wrong: a table, column or index that stops existing, a rename, a
     * truncate, or a MySQL type change. Word boundaries matter - the history has a `truncated` column and a
     * `log_truncated` one, and a grammar without them reports four MySQL migrations instead of one.
     */
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "\\bDROP\\s+TABLE\\b"
                    + "|\\bDROP\\s+COLUMN\\b"
                    + "|\\bDROP\\s+INDEX\\b"
                    + "|\\bRENAME\\s+TO\\b"
                    + "|\\bTRUNCATE\\s+TABLE\\b"
                    + "|\\bALTER\\s+TABLE\\s+\\w+\\s+(MODIFY|CHANGE)\\b",
            Pattern.CASE_INSENSITIVE);

    private record Migration(String name, int version, Path file, List<String> destructive) {}

    @Test
    void bothDialectsCarryTheSameMigrations() throws IOException {
        Map<String, List<String>> byDialect = namesByDialect();
        List<String> sqlite = byDialect.get("sqlite");
        List<String> mysql = byDialect.get("mysql");

        assertTrue(
                sqlite.size() >= FILES_PER_DIALECT_FLOOR,
                "sqlite carries " + sqlite.size() + " migrations, below the floor of " + FILES_PER_DIALECT_FLOOR);
        assertEquals(sqlite, mysql, "the two dialects do not carry the same migration names");
    }

    @Test
    void everyDestructiveMigrationAboveTheReviewedLineIsRegistered() throws IOException {
        Map<String, Row> registered = registry();
        Map<String, Migration> byName = new LinkedHashMap<>();
        for (String dialect : List.of("sqlite", "mysql")) {
            for (Migration migration : scan(dialect)) {
                if (migration.destructive().isEmpty() || migration.version() <= REVIEWED_THROUGH) {
                    continue;
                }
                byName.put(migration.name(), migration);
                assertTrue(
                        registered.containsKey(migration.name()),
                        "migration " + migration.name() + " (" + dialect + ") takes schema away at "
                                + migration.file().getFileName() + ": " + migration.destructive()
                                + "; a migration past V" + REVIEWED_THROUGH
                                + " must be expand-only, or registered in next-archtests/destructive-migrations.tsv"
                                + " as the contract half of an earlier expansion");
            }
        }
        assertTrue(
                byName.isEmpty() || !registered.isEmpty(),
                "the scan found " + byName.size() + " destructive migrations past the reviewed line but read no"
                        + " registry rows: check that destructive-migrations.tsv was parsed");
    }

    @Test
    void aRegisteredContractHalfNamesAnEarlierExpansion() throws IOException {
        Map<String, Row> registered = registry();
        Map<String, Integer> versions = new TreeMap<>();
        for (Migration migration : scan("mysql")) {
            versions.put(migration.name(), migration.version());
        }
        List<String> released = releasedVersions();
        for (Row row : registered.values()) {
            String name = row.migration();
            assertTrue(versions.containsKey(name), "the registry names a migration the tree does not carry: " + name);
            assertTrue(
                    versions.containsKey(row.expandedIn()),
                    "the contract half " + name + " names " + row.expandedIn() + " as the expansion that came"
                            + " first, and no such migration exists");
            assertTrue(
                    versions.get(row.expandedIn()) < versions.get(name),
                    "the contract half " + name + " names " + row.expandedIn() + " as its expansion, but that"
                            + " ships later - contracting before expanding is the outage this rule exists to stop");
            assertTrue(
                    released.contains(row.expandedInVersion()),
                    "the contract half " + name + " names " + row.expandedInVersion() + " as the released version"
                            + " that carried the expansion, and next-archtests/version-ledger.tsv has no such"
                            + " row: a contract half may only follow a release, not a branch. Ledger: " + released);
            assertFalse(
                    row.expandedInVersion().equals(released.getLast()),
                    "the contract half " + name + " names " + row.expandedInVersion() + ", the newest ledger"
                            + " row - that is the release being assembled, and the expansion has to have shipped"
                            + " before the removal does");
        }
    }

    @Test
    void postgresqlCarriesEverySliceAboveTheParityFloor() throws IOException {
        List<Migration> sqlite = scan("sqlite");
        List<Migration> postgres = scan("postgresql");
        Set<Integer> exempt = postgresqlExemptions();
        List<String> failures = new ArrayList<>();
        for (Migration migration : sqlite) {
            if (migration.version() < POSTGRESQL_PARITY_FLOOR) {
                continue;
            }
            String slice = migration.name().substring(migration.name().indexOf("__") + 2);
            slice = slice.substring(0, slice.length() - ".sql".length());
            boolean carried = false;
            for (Migration candidate : postgres) {
                String content = RepoTree.read(candidate.file());
                if (candidate.name().contains(slice) || content.matches("(?s).*\\bV" + migration.version() + "\\b.*")) {
                    carried = true;
                    break;
                }
            }
            if (!carried && !exempt.contains(migration.version())) {
                failures.add("V" + migration.version() + "__" + slice + " has no PostgreSQL increment naming it"
                        + " and no row in next-archtests/postgresql-parity-exemptions.tsv");
            }
        }
        assertTrue(failures.isEmpty(), "PostgreSQL parity failed:\n  " + String.join("\n  ", failures));

        List<Integer> versions =
                postgres.stream().map(Migration::version).sorted().toList();
        int highest = versions.getLast();
        for (int version = 1; version <= highest; version++) {
            assertTrue(
                    versions.contains(version),
                    "PostgreSQL migrations skip V" + version + "; the terminal baseline and its increments must be"
                            + " contiguous");
        }
        long numbered = 0;
        for (Migration migration : postgres) {
            if (migration.version() > 1
                    && Pattern.compile("\\bV\\d{3}\\b")
                            .matcher(RepoTree.read(migration.file()))
                            .find()) {
                numbered++;
            }
        }
        assertTrue(
                numbered >= 5,
                "only " + numbered + " PostgreSQL increments name a SQLite/MySQL version; the parity scan has lost"
                        + " its witness");
    }

    @Test
    void theGrammarStillSeesTheHistoryItWasSizedOn() throws IOException {
        for (String dialect : List.of("sqlite", "mysql")) {
            long destructive = scan(dialect).stream()
                    .filter(migration -> migration.version() <= REVIEWED_THROUGH)
                    .filter(migration -> !migration.destructive().isEmpty())
                    .count();
            assertEquals(
                    HISTORIC_DESTRUCTIVE_FLOOR.get(dialect),
                    (int) destructive,
                    "the grammar found " + destructive + " destructive migrations under V" + REVIEWED_THROUGH
                            + " in " + dialect + " where it was sized on " + HISTORIC_DESTRUCTIVE_FLOOR.get(dialect)
                            + ": either history moved, or the grammar stopped seeing it");
        }
    }

    /**
     * The reviewed exceptions: a SQLite/MySQL slice that is intentionally not carried as a PostgreSQL increment,
     * with the reason in the second column. Empty today; new rows must be schema-neutral or already covered by
     * the terminal baseline.
     */
    private static Set<Integer> postgresqlExemptions() throws IOException {
        Path file = RepoTree.root().resolve("next-archtests/postgresql-parity-exemptions.tsv");
        Set<Integer> out = new TreeSet<>();
        if (!Files.exists(file)) {
            return out;
        }
        for (String line : RepoTree.read(file).split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", -1);
            assertEquals(2, columns.length, "exemption row is not two columns: " + line);
            out.add(Integer.parseInt(columns[0].trim().replaceFirst("^V", "")));
        }
        return out;
    }

    private static Map<String, List<String>> namesByDialect() throws IOException {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String dialect : List.of("sqlite", "mysql")) {
            out.put(dialect, scan(dialect).stream().map(Migration::name).toList());
        }
        return out;
    }

    private static List<Migration> scan(String dialect) throws IOException {
        Path directory = RepoTree.root()
                .resolve("next-platform-starter/src/main/resources/db/migration")
                .resolve(dialect);
        List<Migration> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.sorted().toList()) {
                Matcher matcher = NAME.matcher(file.getFileName().toString());
                if (!matcher.matches()) {
                    continue;
                }
                out.add(new Migration(
                        file.getFileName().toString(),
                        Integer.parseInt(matcher.group(1)),
                        file,
                        destructiveStatements(RepoTree.read(file))));
            }
        }
        return out;
    }

    /** The destructive statements in one migration, with comments and quoted literals removed first. */
    private static List<String> destructiveStatements(String sql) {
        return Arrays.stream(withoutCommentsAndLiterals(sql).split(";"))
                .filter(statement -> DESTRUCTIVE.matcher(statement).find())
                .map(statement -> statement
                        .trim()
                        .replaceAll("\\s+", " ")
                        .substring(0, Math.min(90, statement.trim().length())))
                .toList();
    }

    private static String withoutCommentsAndLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean quoted = false;
        boolean lineComment = false;
        for (int index = 0; index < sql.length(); index++) {
            char current = sql.charAt(index);
            char next = index + 1 < sql.length() ? sql.charAt(index + 1) : '\0';
            if (lineComment) {
                if (current == '\n') {
                    lineComment = false;
                    out.append(current);
                }
                continue;
            }
            if (!quoted && current == '-' && next == '-') {
                lineComment = true;
                index++;
                continue;
            }
            if (current == '\'') {
                quoted = !quoted;
                out.append(' ');
                continue;
            }
            out.append(quoted ? ' ' : current);
        }
        return out.toString();
    }

    /**
     * The registry: one row per destructive migration past the reviewed line, naming the release that expanded
     * first. The note is a person's judgement about why the pair is safe; this test only reads the two columns
     * it can check.
     */
    private record Row(String migration, String expandedIn, String expandedInVersion, String dialects) {}

    private static Map<String, Row> registry() throws IOException {
        Path file = RepoTree.root().resolve("next-archtests/destructive-migrations.tsv");
        Map<String, Row> out = new LinkedHashMap<>();
        for (String line : RepoTree.read(file).split("\n")) {
            if (line.isBlank() || line.trim().startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", -1);
            assertEquals(5, columns.length, "registry row is not five columns: " + line);
            out.put(
                    columns[0].trim(),
                    new Row(columns[0].trim(), columns[2].trim(), columns[3].trim(), columns[1].trim()));
        }
        return out;
    }

    /**
     * The versions the ledger claims were released, newest last. A contract half names one of these rather than
     * only a migration file: "the expansion shipped" is a release fact, and the ledger is where releases are
     * recorded. Nothing may be contracted before the release that expanded it is in the ledger.
     */
    private static List<String> releasedVersions() throws IOException {
        List<String> out = new ArrayList<>();
        for (String line : RepoTree.read(RepoTree.root().resolve("next-archtests/version-ledger.tsv"))
                .split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("version\t")) {
                continue;
            }
            out.add(line.split("\t", -1)[0].trim());
        }
        return out;
    }
}
