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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The deployment script is where the audit trail's append-only promise is kept outside the repository
 * code, and its own header states the duty this test checks: the grant list has to cover every table the
 * migrations create. The failure it warns about is silent in build terms — a table missing from the list
 * is a table the runtime account cannot touch, which surfaces as a failed deployment on somebody's
 * first production boot, not as a failed test here.
 *
 * <p>The table set is therefore scanned, never copied from the script: a hand-written list of tables to
 * check would have exactly the blind spot this file is about (a new migration nobody remembered to add).
 * The privilege tiers are the opposite shape and deliberately hand-written, because which tier a new
 * table belongs to is a decision this file has to be told, not a fact it can infer.
 */
class DeploymentPrivilegesInventoryTest {

    /**
     * The dialects a deployment script exists for, each mapped to its own migration directory. SQLite
     * ships no two-account split - the standalone delivery owns its file - so the grant duty is asserted
     * where it exists: MySQL and PostgreSQL.
     */
    private static final Map<String, String> DIALECTS = Map.of(
            "mysql", "db/deploy/mysql-privileges.sql",
            "postgresql", "db/deploy/postgresql-grants.sql");

    /**
     * Tables the runtime account may write but never rewrite. Anything the migrations create and does not
     * appear here is expected to carry the full set of row-level DML.
     */
    private static final Set<String> APPEND_ONLY_TABLES = Set.of(
            "audit_event",
            "audit_read_event",
            "saga_step",
            "script_run",
            "build_release_step",
            "pipeline_stage_upstream_artifact",
            "pipeline_cross_tenant_artifact_link");

    /**
     * Tables the runtime account may read but never write. The audit vocabulary is the first of these: rows
     * are seeded by a migration under the owner connection, and the runtime's INSERT into audit_event is
     * checked against them by a foreign key - a runtime that could add a verb would be able to enlarge the
     * vocabulary its own trail is interpreted by.
     */
    private static final Set<String> READ_ONLY_TABLES = Set.of("audit_action");

    private static final Set<String> ROW_DML = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final Set<String> APPEND_ONLY_DML = Set.of("SELECT", "INSERT");
    private static final Set<String> READ_ONLY_DML = Set.of("SELECT");

    /** Floors, not constants to match: an empty parse has to report a broken scan, not an empty duty. */
    private static final int TABLES_FLOOR = 9;

    private static final int GRANTS_FLOOR = 9;

    /**
     * One ordered scan of both verbs: within one file the drops come before the creates (a dump's shape,
     * and the postgresql baseline's), so applying them in text order is what leaves a table present iff its
     * last statement about it is a CREATE.
     */
    private static final Pattern DDL = Pattern.compile("CREATE TABLE (\\w+) \\(|DROP TABLE(?: IF EXISTS)? (\\w+)");

    private static final Pattern GRANT =
            Pattern.compile("GRANT\\s+(.+?)\\s+ON\\s+(\\S+)\\s+TO\\s+([^\\s;]+)", Pattern.DOTALL);
    private static final Pattern CREATE_USER = Pattern.compile("CREATE USER (?:IF NOT EXISTS )?'([^']+)'@'([^']+)'");
    private static final Pattern CREATE_ROLE = Pattern.compile("CREATE ROLE (\\w+)");

    @Test
    void everyTableTheMigrationsCreateIsNamedByAGrantInTheDeploymentScript() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> dialect : DIALECTS.entrySet()) {
            Set<String> created = createdTables(dialect.getKey());
            Map<String, Set<String>> granted = tableGrants(dialect.getValue());
            if (!created.equals(granted.keySet())) {
                problems.add(dialect.getKey() + ": migrations create " + created + " while the script names "
                        + granted.keySet());
            }
        }
        assertTrue(
                problems.isEmpty(),
                "the migrations and their deployment script no longer name the same tables - a table missing "
                        + "from the script is one the runtime account cannot touch at all, and a table in the "
                        + "script that no migration creates is a grant that guards nothing: " + problems);
    }

    @Test
    void thePrivilegeTierOfEveryTableIsTheOneThisFileDeclares() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> dialect : DIALECTS.entrySet()) {
            Map<String, Set<String>> granted = tableGrants(dialect.getValue());
            Map<String, Set<String>> expected = new TreeMap<>();
            for (String table : createdTables(dialect.getKey())) {
                expected.put(
                        table,
                        APPEND_ONLY_TABLES.contains(table)
                                ? APPEND_ONLY_DML
                                : READ_ONLY_TABLES.contains(table) ? READ_ONLY_DML : ROW_DML);
            }
            if (!expected.equals(granted)) {
                problems.add(dialect.getKey() + ": expected " + expected + " but the script grants " + granted);
            }
        }
        assertTrue(
                problems.isEmpty(),
                "a grant tier changed shape - the audit trail in particular is promised INSERT and SELECT and "
                        + "nothing else, because the engines have no other way to make a row unwritable once it "
                        + "exists: " + problems);
    }

    @Test
    void theApplicationRoleIsNeverGrantedMoreThanOneTableAtATime() throws IOException {
        List<String> schemaWide = new ArrayList<>();
        for (Map.Entry<String, String> dialect : DIALECTS.entrySet()) {
            String role = applicationRole(dialect.getValue());
            schemaWide.addAll(grants(dialect.getValue()).stream()
                    .filter(grant ->
                            grant.grantee().equals(role) && grant.table().indexOf('*') >= 0)
                    .map(Grant::describe)
                    .toList());
        }

        assertTrue(
                schemaWide.isEmpty(),
                "the role the application connects as now holds a wildcard grant: " + schemaWide
                        + " - a schema-wide grant re-opens exactly what this file exists to close, because it "
                        + "carries UPDATE and DELETE over the append-only tables too. The recorded deployment "
                        + "temptation was to hand this role DDL so Flyway can migrate; that is the decision the "
                        + "handoff leaves to a person, and a wildcard grant makes it without asking.");
    }

    @Test
    void theScanSeesTheWholeSurfaceItClaimsToCompare() throws IOException {
        int tables = 0;
        int grants = 0;
        boolean sawAppendOnly = false;
        for (Map.Entry<String, String> dialect : DIALECTS.entrySet()) {
            Set<String> created = createdTables(dialect.getKey());
            List<Grant> parsed = grants(dialect.getValue());
            tables += created.size();
            grants += parsed.size();
            sawAppendOnly |= parsed.stream().anyMatch(grant -> APPEND_ONLY_TABLES.contains(grant.table()));
            assertTrue(
                    created.containsAll(APPEND_ONLY_TABLES),
                    "this test registers a table the " + dialect.getKey() + " migrations do not create: "
                            + difference(APPEND_ONLY_TABLES, created));
            assertFalse(
                    tableGrants(dialect.getValue()).isEmpty(),
                    dialect.getKey() + ": " + parsed.size() + " grants were parsed but none of them is attributed to "
                            + applicationRole(dialect.getValue()));
        }
        System.out.println("[privileges] tables=" + tables + " grants=" + grants + " appendOnly="
                + APPEND_ONLY_TABLES.size() + " dialects=" + DIALECTS.keySet());

        assertTrue(
                tables >= TABLES_FLOOR,
                "the migration scans found " + tables + " tables, below the floor of " + TABLES_FLOOR
                        + " - the scan is broken, not the schema");
        assertTrue(
                grants >= GRANTS_FLOOR,
                "the script parses found " + grants + " grants, below the floor of " + GRANTS_FLOOR
                        + " - the scripts are being read wrong, and an empty reading would pass every comparison above");
        assertTrue(
                sawAppendOnly,
                "no grant line names an append-only table, so the tier this file is for is not being read at all");
    }

    /**
     * The role the script provisions: MySQL's {@code CREATE USER ... @'%'} on one dialect, PostgreSQL's
     * {@code CREATE ROLE} on the other. Each script must provision exactly one.
     */
    private String applicationRole(String script) throws IOException {
        Matcher users = CREATE_USER.matcher(statements(script));
        List<String> roles = new ArrayList<>();
        while (users.find()) {
            roles.add("'" + users.group(1) + "'@'" + users.group(2) + "'");
        }
        if (!roles.isEmpty()) {
            assertEquals(
                    List.of("'lightningpom_app'@'%'"),
                    roles,
                    "the mysql deployment script no longer provisions exactly the one role this test reads "
                            + "grants for");
            return roles.getFirst();
        }
        Matcher pgRole = CREATE_ROLE.matcher(statements(script));
        List<String> pgRoles = new ArrayList<>();
        while (pgRole.find()) {
            pgRoles.add(pgRole.group(1));
        }
        assertEquals(
                List.of("lightningpom_app"),
                pgRoles,
                "the postgresql deployment script no longer provisions exactly the one role this test reads "
                        + "grants for, so which grantee is the application is no longer a fact of the file");
        return pgRoles.getFirst();
    }

    private Map<String, Set<String>> tableGrants(String script) throws IOException {
        String role = applicationRole(script);
        Map<String, Set<String>> byTable = new TreeMap<>();
        for (Grant grant : grants(script)) {
            if (grant.grantee().equals(role)) {
                byTable.merge(grant.table(), grant.privileges(), (held, added) -> {
                    Set<String> together = new TreeSet<>(held);
                    together.addAll(added);
                    return Set.copyOf(together);
                });
            }
        }
        return byTable;
    }

    private List<Grant> grants(String script) throws IOException {
        List<Grant> parsed = new ArrayList<>();
        Matcher grant = GRANT.matcher(statements(script));
        while (grant.find()) {
            Set<String> privileges = Arrays.stream(grant.group(1).toUpperCase().split(","))
                    .map(String::trim)
                    .filter(word -> !word.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
            parsed.add(new Grant(privileges, tableOf(grant.group(2)), grant.group(3)));
        }
        return parsed;
    }

    /** The table a grant names, without its schema qualifier; a wildcard stays a wildcard. */
    private static String tableOf(String qualified) {
        String table = qualified.substring(qualified.lastIndexOf('.') + 1);
        return table.replace("`", "").replace(";", "").trim();
    }

    private Set<String> createdTables(String dialect) throws IOException {
        Set<String> tables = new LinkedHashSet<>();
        for (String migration : migrations(dialect)) {
            String sql = resource("db/migration/" + dialect + "/" + migration);
            Matcher ddl = DDL.matcher(sql);
            while (ddl.find()) {
                if (ddl.group(1) != null) {
                    tables.add(ddl.group(1));
                } else {
                    // A later DROP removes what an earlier CREATE added: a retired table must not stay in
                    // the set and demand a grant for a table that no longer exists.
                    tables.remove(ddl.group(2));
                }
            }
        }
        return tables;
    }

    private List<String> migrations(String dialect) throws IOException {
        var dir = getClass().getClassLoader().getResource("db/migration/" + dialect);
        assertNotNull(dir, "no db/migration/" + dialect + " on the classpath");
        try (var files = Files.list(Path.of(dir.toURI()))) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .sorted(Comparator.comparingInt(name -> Integer.parseInt(name.substring(1, name.indexOf("__")))))
                    .toList();
        } catch (URISyntaxException impossible) {
            throw new IOException("cannot list db/migration/" + dialect, impossible);
        }
    }

    /**
     * The script without its comment lines. This is not tidying: the guidance at the foot of the file
     * recommends a schema-wide grant to a second, human-operated role, and reading it as an instruction
     * would make this test fail for a line an operator is meant to run by hand.
     */
    private String statements(String path) throws IOException {
        return resource(path)
                .lines()
                .filter(line -> !line.stripLeading().startsWith("--"))
                .collect(Collectors.joining("\n"));
    }

    private String resource(String path) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "missing classpath resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        return left.stream().filter(value -> !right.contains(value)).collect(Collectors.toUnmodifiableSet());
    }

    private record Grant(Set<String> privileges, String table, String grantee) {
        private String describe() {
            return "GRANT " + privileges + " ON " + table + " TO " + grantee;
        }
    }
}
