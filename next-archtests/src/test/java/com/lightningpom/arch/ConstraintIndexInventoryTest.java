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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The named indexes and unique constraints, compared between the two dialects and against the tests that
 * violate them.
 *
 * <p>An earlier hand survey measured this axis and wrote the finding into the handoff: four named unique objects,
 * "five indexes", and {@code uq_agent_name} being {@code (tenant_id, name)} rather than a global {@code name} —
 * which is what lets two tenants each manage a machine called {@code web-01}. The count in that sentence was
 * wrong the day it was written: the sixth index, {@code idx_file_transfer_age}, arrived with V6 on 2026-11-02
 * (`83ff504`), two days before that survey. Nothing here re-argues the facts; it makes the list an input, so the
 * next rename or dropped constraint shows up as a red build instead of as a sentence nobody re-counted.
 *
 * <p>What this deliberately does <em>not</em> check: that an index names a column its table declares. That
 * failure cannot survive a single boot on either engine — both deliveries run these scripts before any test body
 * executes — while an unaccounted column width can, which is why the width side is pinned in
 * {@link BoundedColumnInventoryTest} and this class is about the parity of the names and the liveness of the
 * four constraints.
 */
class ConstraintIndexInventoryTest {

    /** A floor, not a target: 10 objects are named today, and an empty listing is a broken scan, not a schema. */
    private static final int OBJECTS_FLOOR = 10;

    private static final Pattern INDEX = Pattern.compile(
            "CREATE\\s+(UNIQUE\\s+)?(?:INDEX|KEY)\\s+(\\w+)\\s+ON\\s+(\\w+)\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)",
            Pattern.CASE_INSENSITIVE);

    /**
     * The five unique objects, each with the test that drives a real collision through it on a real engine. A
     * unique constraint nobody has violated is a claim about the schema, not a behaviour anybody has seen.
     */
    private static final Map<String, String> UNIQUE_OBJECTS = uniqueObjects();

    private static Map<String, String> uniqueObjects() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put(
                "uq_monitor_item_name",
                "next-observability/src/test/java/com/lightningpom/observability/infra/jdbc/monitor/JdbcMonitorStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_agent_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/agent/JdbcAgentStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_agent_public_key",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/agent/JdbcAgentStoreTest.java#onePublicKeyCannotBelongToTwoAgents");
        out.put(
                "uq_agent_active_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/agent/JdbcAgentStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_agent_active_public_key",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/agent/JdbcAgentStoreTest.java#onePublicKeyCannotBelongToTwoAgents");
        out.put(
                "uq_app_user_login",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/identity/JdbcUserStoreTest.java#loginNamesAreGloballyUnique");
        out.put(
                "uq_tenant_display_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/identity/JdbcTenantStoreTest.java#displayNamesAreUniqueExactAndCaseSensitive");
        out.put(
                "ux_enrollment_code_digest",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/enroll/JdbcEnrollmentCodeStoreTest.java#oneDigestBelongsToOneTenantOnly");
        out.put(
                "uq_asset_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/asset/JdbcAssetStoreTest.java#aSecondNameIsRefusedPerTenantOnly");
        out.put(
                "uq_script_name",
                "next-asset-operations/src/test/java/com/lightningpom/asset/infra/jdbc/script/JdbcScriptStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_script_trigger_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/script/JdbcScriptTriggerStoreTest.java#oneNamePerScriptOnly");
        out.put(
                "uq_script_trigger_token",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/script/JdbcScriptTriggerStoreTest.java#oneDigestBelongsToOneTriggerOnlyAcrossTenants");
        out.put(
                "uq_build_trigger_token",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildTriggerStoreTest.java#aSecondRowWithTheSameTokenHashIsRefusedAcrossTenants");
        out.put(
                "uq_build_trigger_name",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildTriggerStoreTest.java#aNameIsUniquePerConfig");
        out.put(
                "uq_operator_session_digest",
                "next-identity-access/src/test/java/com/lightningpom/identity/infra/jdbc/identity/JdbcOperatorSessionRegistryTest.java#oneDigestBelongsToOneSessionOnly");
        out.put(
                "uq_app_user_oidc_user",
                "next-identity-access/src/test/java/com/lightningpom/identity/infra/jdbc/identity/JdbcOidcIdentityStoreTest.java#oneAccountHasOneSubjectPerIssuer");
        out.put(
                "uq_account_invitation_digest",
                "next-identity-access/src/test/java/com/lightningpom/identity/infra/jdbc/identity/JdbcAccountInvitationStoreTest.java#oneDigestBelongsToOneInvitationOnly");
        out.put(
                "uq_docker_registry_host",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/docker/JdbcDockerRegistryStoreTest.java#oneHostPerTenantOnly");
        out.put(
                "uq_git_repository_url",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcGitRepositoryStoreTest.java#oneUrlPerTenantOnly");
        out.put(
                "uq_git_repository_svn_url",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcGitRepositoryStoreTest.java#oneSvnUrlPerTenantOnly");
        out.put(
                "uq_build_config_name",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildConfigStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_build_run_number",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildRunStoreTest.java#theUniqueNumberRefusesADuplicate");
        out.put(
                "uq_build_release_running",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildReleaseStoreTest.java#aSecondRunningReleaseIsRefused");
        out.put(
                "uq_build_release_target",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildReleaseStoreTest.java#theSamePlaceCannotBeNamedTwiceInOneBatch");
        out.put(
                "uq_build_release_file_path",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildReleaseFileStoreTest.java#theSamePathCannotBeCapturedTwice");
        out.put(
                "uq_build_release_rollback_running",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/build/JdbcBuildReleaseRollbackStoreTest.java#aSecondRollbackOverTheSameReleaseIsRefused");
        out.put(
                "uq_agent_metric_sample_time",
                "next-observability/src/test/java/com/lightningpom/observability/infra/jdbc/observation/JdbcMetricHistoryStoreTest.java#aDuplicateSampleAtTheSameInstantIsDropped");
        out.put(
                "uq_alert_rule_name",
                "next-observability/src/test/java/com/lightningpom/observability/infra/jdbc/alert/JdbcAlertRuleStoreTest.java#aDuplicateNameIsRefusedByTheStoreAndAChannelCanBeChecked");
        out.put(
                "uq_alert_channel_name",
                "next-platform-starter/src/test/java/com/lightningpom/platform/infra/jdbc/alert/JdbcAlertChannelStoreTest.java#oneNamePerTenantOnly");
        out.put(
                "uq_pipeline_trigger_id",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineTriggerStoreTest.java#oneTriggerIdCannotBelongToTwoTenants");
        out.put(
                "uq_pipeline_run_active",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/MysqlPipelineStoreTest.java#concurrentActiveSlotInsertsLeaveExactlyOneRun");
        out.put(
                "uq_pipeline_run_key_active",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java#v2QueuedRunsDoNotOccupyTheConcurrencySlotAndOneKeyCanHoldMultipleActiveRuns");
        out.put(
                "uq_pipeline_stage_attempt",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java#v2UniqueKeysRejectDuplicateAggregateAttemptLogAndArtifact");
        out.put(
                "uq_pipeline_stage_aggregate",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java#v2UniqueKeysRejectDuplicateAggregateAttemptLogAndArtifact");
        out.put(
                "uq_pipeline_log_seq",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java#v2UniqueKeysRejectDuplicateAggregateAttemptLogAndArtifact");
        out.put(
                "uq_pipeline_artifact_root",
                "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java#v2UniqueKeysRejectDuplicateAggregateAttemptLogAndArtifact");
        out.put(
                "uq_service_definition_name",
                "next-asset-operations/src/test/java/com/lightningpom/asset/infra/jdbc/service/JdbcServiceDefinitionStoreTest.java#oneNamePerAgentOnly");
        out.put(
                "SPRING_SESSION_IX1",
                "next-identity-access/src/test/java/com/lightningpom/identity/controlplane/ClusterSessionStoreTest.java#aSecondRowCannotReuseTheSameSessionId");
        return out;
    }

    @Test
    void bothDialectsNameTheSameIndexesOverTheSameColumns() throws IOException {
        Map<String, Shape> mysql = scanFor("mysql");
        Map<String, Shape> sqlite = scanFor("sqlite");

        assertEquals(
                mysql.keySet(),
                sqlite.keySet(),
                "an index object exists in one dialect only: "
                        + "mysql-only=" + difference(mysql.keySet(), sqlite.keySet()) + " sqlite-only="
                        + difference(sqlite.keySet(), mysql.keySet()) + " - the two engines would then enforce"
                        + " different shapes of row from the same code");

        List<String> shapeDiffers = new ArrayList<>();
        for (Map.Entry<String, Shape> entry : mysql.entrySet()) {
            Shape logical = logicalShape(entry.getValue());
            Shape other = logicalShape(sqlite.get(entry.getKey()));
            if (!logical.equals(other)) {
                shapeDiffers.add(
                        entry.getKey() + " mysql{" + entry.getValue() + "} sqlite{" + sqlite.get(entry.getKey()) + "}");
            }
        }
        assertTrue(
                shapeDiffers.isEmpty(),
                "these objects are named in both dialects but declared over a"
                        + " different table or column list, which is how a uniqueness rule quietly changes meaning:"
                        + " " + shapeDiffers);
    }

    /**
     * The fact the hand survey established, now a claim: {@code uq_agent_name} is per tenant, so two tenants
     * may each enroll a machine called {@code web-01}. Dropping {@code tenant_id} from that key would make the
     * second tenant's enrollment fail with a name clash, and nothing in the Java layer would say why.
     */
    @Test
    void theAgentNameKeyIsPerTenantAndTheOtherThreeAreGlobal() throws IOException {
        Map<String, Shape> scanned = scanFor("mysql");

        assertEquals(
                "agent",
                scanned.get("uq_agent_name").table(),
                "uq_agent_name is no longer on the agent"
                        + " table, so the multi-tenant reading below has to be re-done");
        assertEquals(
                "tenant_id,name",
                scanned.get("uq_agent_name").columns(),
                "uq_agent_name no longer keys on"
                        + " the tenant: a machine name that two tenants are each entitled to reuse now collides, and"
                        + " the refusal arrives as AgentNameAlreadyTakenException for a caller who did nothing wrong");
        assertEquals(
                "agent",
                scanned.get("uq_agent_public_key").table(),
                "identity is resolved from the key"
                        + " before any tenant context exists (AgentSessionHandler does that), so this one has to stay"
                        + " on the machine, not on a tenant");
        assertEquals(
                "public_key",
                scanned.get("uq_agent_public_key").columns(),
                "uq_agent_public_key no longer" + " keys on the key alone: one key pair could then be managed twice");
        assertEquals(
                "app_user",
                scanned.get("uq_app_user_login").table(),
                "accounts are global by design, and"
                        + " the key that says so lives on the person rather than on a tenant");
        assertEquals(
                "login_name",
                scanned.get("uq_app_user_login").columns(),
                "accounts are global by design;"
                        + " a per-tenant login key would let two tenants claim the same person's name");
        assertEquals(
                "digest",
                scanned.get("ux_enrollment_code_digest").columns(),
                "the digest is the only" + " lookup a redeeming machine can supply, so it cannot be scoped");
        assertTrue(
                scanned.get("uq_agent_name").unique()
                        && scanned.get("uq_agent_public_key").unique()
                        && scanned.get("uq_app_user_login").unique()
                        && scanned.get("ux_enrollment_code_digest").unique(),
                "one of these four stopped being a UNIQUE index, and the collision that the witness tests in"
                        + " UNIQUE_OBJECTS drive would then become a second row rather than a refusal");
    }

    @Test
    void everyUniqueConstraintIsViolatedByATestThatExistsOnDisk() throws IOException {
        Set<String> unique = new LinkedHashSet<>();
        scanFor("mysql").forEach((name, shape) -> {
            if (shape.unique()) {
                unique.add(name);
            }
        });
        assertEquals(
                UNIQUE_OBJECTS.keySet(),
                unique,
                "the set of unique objects moved: the scan found " + unique + " while this class accounts for "
                        + UNIQUE_OBJECTS.keySet());

        List<String> missingWitness = new ArrayList<>();
        for (Map.Entry<String, String> entry : UNIQUE_OBJECTS.entrySet()) {
            String witness = entry.getValue();
            int split = witness.indexOf('#');
            String source = readSource(witness.substring(0, split));
            if (!source.contains("void " + witness.substring(split + 1) + "(")) {
                missingWitness.add(
                        entry.getKey() + " names " + witness + ", which does not contain a method" + " by that name");
            }
        }
        assertTrue(
                missingWitness.isEmpty(),
                "these constraints are registered as violated on a real engine by"
                        + " a test that is not there - a renamed or deleted witness silently turns the account back"
                        + " into prose: " + missingWitness);
    }

    @Test
    void theScanSeesBothDialectsAndTheWholeObjectSet() throws IOException {
        Map<String, Shape> mysql = scanFor("mysql");
        Map<String, Shape> sqlite = scanFor("sqlite");
        List<String> uniqueNames = new ArrayList<>();
        mysql.forEach((name, shape) -> {
            if (shape.unique()) {
                uniqueNames.add(name);
            }
        });
        System.out.println("[indexes] mysql=" + mysql.size() + " sqlite=" + sqlite.size() + " unique=" + uniqueNames
                + " plain=" + (mysql.size() - uniqueNames.size()));

        assertTrue(
                mysql.size() >= OBJECTS_FLOOR,
                "the scan found " + mysql.size() + " named index objects in"
                        + " the mysql migrations, below the floor of " + OBJECTS_FLOOR + " - the scanner is not reading"
                        + " the files, which is not the same finding as a missing index");
        assertEquals(mysql.size(), sqlite.size(), "the two dialects name a different number of index objects");
        assertEquals(
                38,
                uniqueNames.size(),
                "the number of unique objects moved, and UNIQUE_OBJECTS has to be"
                        + " re-read with it - each one needs a witness that drives a real collision through it");
    }

    private static Shape logicalShape(Shape shape) {
        if (!"agent".equals(shape.table())) {
            return shape;
        }
        return new Shape(
                shape.unique(),
                shape.table(),
                shape.columns().replace("active_name", "name").replace("active_public_key", "LOWER(public_key)"));
    }

    /** One named index object: what it enforces, on which table, over which columns. */
    private record Shape(boolean unique, String table, String columns) {

        @Override
        public String toString() {
            return (unique ? "UNIQUE " : "") + table + "(" + columns + ")";
        }
    }

    private static Map<String, Shape> scanFor(String dialect) throws IOException {
        Map<String, Shape> out = new TreeMap<>();
        for (Path migration : migrationFiles(dialect)) {
            String sql = Files.readString(migration);
            Matcher found = INDEX.matcher(sql);
            while (found.find()) {
                out.put(
                        found.group(2),
                        new Shape(
                                found.group(1) != null,
                                found.group(3),
                                found.group(4).replaceAll("\\s", "")));
            }
        }
        return out;
    }

    /**
     * The migration files of one dialect, read off the built resources directory rather than the classpath: by
     * the time the full gates reach this module, the sibling whose resources these are has been packaged, and a
     * jar entry is not a filesystem path. Measured the same way as the column-width inventory's note on that trap.
     */
    private static List<Path> migrationFiles(String dialect) throws IOException {
        Path dir = null;
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var modules = Files.list(root)) {
                dir = modules.map(module -> module.resolve("target")
                                .resolve("classes")
                                .resolve("db")
                                .resolve("migration")
                                .resolve(dialect))
                        .filter(Files::isDirectory)
                        .findFirst()
                        .orElse(null);
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
            if (dir != null) {
                break;
            }
        }
        assertNotNull(
                dir,
                "no */target/classes/db/migration/" + dialect + " on disk - the module whose"
                        + " migrations this class reads was not built here");
        try (var files = Files.list(dir)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".sql"))
                    .sorted(Comparator.comparingInt(
                            path -> versionOf(path.getFileName().toString())))
                    .toList();
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot list " + dir, unreadable);
        }
    }

    private static int versionOf(String name) {
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    /** A repository-relative source file, read from disk so the claim is about the tree and not the build. */
    private static String readSource(String relative) {
        Path here = Path.of(System.getProperty("user.dir"));
        for (Path candidate : List.of(here.resolve(relative), here.getParent().resolve(relative))) {
            if (Files.isRegularFile(candidate)) {
                try {
                    return Files.readString(candidate);
                } catch (IOException unreadable) {
                    throw new UncheckedIOException("cannot read " + candidate, unreadable);
                }
            }
        }
        throw new AssertionError("cannot read " + relative + " from " + here + " or its parent - the account"
                + " in this class points at a file that is not in the tree");
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> out = new LinkedHashSet<>(left);
        out.removeAll(right);
        return out;
    }
}
