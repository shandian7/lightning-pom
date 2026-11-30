package com.lightningpom.infra.jdbc;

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

    private static final String DEPLOY_SCRIPT = "db/deploy/mysql-privileges.sql";
    private static final String MIGRATION_DIR = "db/migration/mysql";

    /**
     * Tables the runtime account may write but never rewrite. Anything the migrations create and does not
     * appear here is expected to carry the full set of row-level DML.
     */
    private static final Set<String> APPEND_ONLY_TABLES = Set.of(
            "audit_event",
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

    private static final Pattern CREATE_TABLE = Pattern.compile("CREATE TABLE (\\w+) \\(");
    private static final Pattern DROP_TABLE = Pattern.compile("DROP TABLE(?: IF EXISTS)? (\\w+)");
    private static final Pattern GRANT =
            Pattern.compile("GRANT\\s+(.+?)\\s+ON\\s+(\\S+)\\s+TO\\s+([^\\s;]+)", Pattern.DOTALL);
    private static final Pattern CREATE_USER = Pattern.compile("CREATE USER (?:IF NOT EXISTS )?'([^']+)'@'([^']+)'");

    @Test
    void everyTableTheMigrationsCreateIsNamedByAGrantInTheDeploymentScript() throws IOException {
        Set<String> created = createdTables();
        Map<String, Set<String>> granted = tableGrants();

        assertEquals(
                created,
                granted.keySet(),
                "the migrations and the deployment script no longer name the same tables - a table missing "
                        + "from the script is one the runtime account cannot touch at all, and a table in the "
                        + "script that no migration creates is a grant that guards nothing");
    }

    @Test
    void thePrivilegeTierOfEveryTableIsTheOneThisFileDeclares() throws IOException {
        Map<String, Set<String>> granted = tableGrants();
        Map<String, Set<String>> expected = new TreeMap<>();
        for (String table : createdTables()) {
            expected.put(
                    table,
                    APPEND_ONLY_TABLES.contains(table)
                            ? APPEND_ONLY_DML
                            : READ_ONLY_TABLES.contains(table) ? READ_ONLY_DML : ROW_DML);
        }

        assertEquals(
                expected,
                granted,
                "a grant tier changed shape - the audit trail in particular is promised INSERT and SELECT and "
                        + "nothing else, because MySQL has no other way to make a row unwritable once it exists");
    }

    @Test
    void theApplicationRoleIsNeverGrantedMoreThanOneTableAtATime() throws IOException {
        String role = applicationRole();
        List<String> schemaWide = grants().stream()
                .filter(grant -> grant.grantee().equals(role) && grant.table().indexOf('*') >= 0)
                .map(Grant::describe)
                .toList();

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
        Set<String> created = createdTables();
        List<Grant> parsed = grants();
        System.out.println("[T24-priv] tables=" + created.size() + " grants=" + parsed.size() + " appendOnly="
                + APPEND_ONLY_TABLES.size() + " role=" + applicationRole());

        assertTrue(
                created.size() >= TABLES_FLOOR,
                "the migration scan found " + created.size() + " tables, below the floor of " + TABLES_FLOOR
                        + " - the scan is broken, not the schema");
        assertTrue(
                parsed.size() >= GRANTS_FLOOR,
                "the script parse found " + parsed.size()
                        + " grants, below the floor of " + GRANTS_FLOOR
                        + " - the script is being read wrong, and an empty reading would pass every comparison above");
        assertTrue(
                created.containsAll(APPEND_ONLY_TABLES),
                "this test registers a table the migrations do not create: " + difference(APPEND_ONLY_TABLES, created)
                        + " - the append-only promise would be a claim about a table that is not there");
        assertTrue(
                parsed.stream().anyMatch(grant -> APPEND_ONLY_TABLES.contains(grant.table())),
                "no grant line names an append-only table, so the tier this file is for is not being read at all");
        assertFalse(
                tableGrants().isEmpty(),
                parsed.size() + " grants were parsed but none of them is attributed to "
                        + applicationRole()
                        + " - every comparison above would then be comparing an empty reading, which is how this parse"
                        + " first went green by accident: the grantee swallowed the line's trailing semicolon");
    }

    /** Every {@code CREATE USER} in the file, after comments are dropped: today the script provisions one role. */
    private String applicationRole() throws IOException {
        Matcher users = CREATE_USER.matcher(statements());
        List<String> roles = new ArrayList<>();
        while (users.find()) {
            roles.add("'" + users.group(1) + "'@'" + users.group(2) + "'");
        }
        assertEquals(
                List.of("'lightningpom_app'@'%'"),
                roles,
                "the deployment script no longer provisions exactly the one role this test reads grants for, so "
                        + "which grantee is the application is no longer a fact of the file - the assertions above "
                        + "would be checking a role the application does not connect as");
        return roles.getFirst();
    }

    private Map<String, Set<String>> tableGrants() throws IOException {
        String role = applicationRole();
        Map<String, Set<String>> byTable = new TreeMap<>();
        for (Grant grant : grants()) {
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

    private List<Grant> grants() throws IOException {
        List<Grant> parsed = new ArrayList<>();
        Matcher grant = GRANT.matcher(statements());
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

    private Set<String> createdTables() throws IOException {
        Set<String> tables = new LinkedHashSet<>();
        for (String migration : migrations()) {
            String sql = resource(MIGRATION_DIR + "/" + migration);
            Matcher created = CREATE_TABLE.matcher(sql);
            while (created.find()) {
                tables.add(created.group(1));
            }
            // Migrations are version-ordered, so a later DROP removes what an earlier CREATE added: a
            // retired table must not stay in the set and demand a grant for a table that no longer exists.
            Matcher dropped = DROP_TABLE.matcher(sql);
            while (dropped.find()) {
                tables.remove(dropped.group(1));
            }
        }
        return tables;
    }

    private List<String> migrations() throws IOException {
        var dir = getClass().getClassLoader().getResource(MIGRATION_DIR);
        assertNotNull(dir, "no " + MIGRATION_DIR + " on the classpath");
        try (var files = Files.list(Path.of(dir.toURI()))) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".sql"))
                    .sorted(Comparator.comparingInt(name -> Integer.parseInt(name.substring(1, name.indexOf("__")))))
                    .toList();
        } catch (URISyntaxException impossible) {
            throw new IOException("cannot list " + MIGRATION_DIR, impossible);
        }
    }

    /**
     * The script without its comment lines. This is not tidying: the guidance at the foot of the file
     * recommends a schema-wide grant to a second, human-operated role, and reading it as an instruction
     * would make this test fail for a line an operator is meant to run by hand.
     */
    private String statements() throws IOException {
        return resource(DEPLOY_SCRIPT)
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
