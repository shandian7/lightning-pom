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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every test that can decide not to run, and to which run it defers its claim.
 *
 * <p>The handoff reconciles two build machines by arithmetic: the standalone gate reports forty skips on this
 * Mac, thirty-eight on a Windows box, and §10 names the classes those numbers are made of. That arithmetic has
 * been re-derived by hand every round since the first count and each re-count found the previous sentence stale —
 * because nothing in the build knows the set. Here the set is an input: the test tree is walked and the only
 * hand-written part is the account of why each class steps aside.
 *
 * <p>The reason matters more than the name. A skip is a promise that some claim is being checked elsewhere,
 * later, on a machine that can check it; an earlier cleanup found a label that decided nothing, and a stray
 * {@code assumeTrue} nobody re-reads is the same kind of decoration. The per-class site count is part of the
 * claim for the same reason: a second assumption added to a class already on the list is exactly what moves one
 * machine's total relative to another's.
 *
 * <p>Out of scope, on purpose: the {@code *-delivery} tags. Those select which gate a test belongs to rather
 * than whether it runs at all, the two full gates already count them, and who owns the tag-to-pom pairing is an
 * open question in the handoff. Nor are the per-class item counts here — those belong to a gate log, and §10
 * keeps them from the current run.
 */
class ConditionalTestInventoryTest {

    /** Class-level gating on a configured MySQL server. */
    private static final String MYSQL_URL = "mysql-url";

    private static final String POSTGRESQL_URL = "postgresql-url";

    /** Runs either way and picks its engine from the property — it never reports a skip. */
    private static final String ENGINE_SWITCH = "engine-switch";

    /** {@code Assumptions.assume*} — the family behind every machine-to-machine difference in the totals. */
    private static final String ASSUMPTION = "assumption";

    /** A conditional annotation naming an environment variable rather than a system property. */
    private static final String ENVIRONMENT = "environment";

    /**
     * The engine-switch is recognised as a <em>call</em> to read the property, not as a mention of its name:
     * a scanner that matches on the bare string reads its own patterns as data. Measured the first time this
     * class ran - it reported itself as a test that steps aside.
     */
    /** Any other conditional-execution annotation JUnit offers. Empty today; new use has to be argued in. */
    private static final String OTHER = "other";

    private static final Pattern URL_ANNOTATION = Pattern.compile(
            "^\\s*@(?:[\\w.]+\\.)?Enabled\\w*\\s*\\([^\\n]*lightningpom\\.test\\.mysql\\.url", Pattern.MULTILINE);
    private static final Pattern URL_READ =
            Pattern.compile("System\\.getProperty\\(\"lightningpom\\.test\\.mysql\\.url\"\\)");

    private static final Pattern POSTGRES_URL_ANNOTATION = Pattern.compile(
            "^\\s*@(?:[\\w.]+\\.)?Enabled\\w*\\s*\\([^\\n]*lightningpom\\.test\\.postgresql\\.url", Pattern.MULTILINE);
    private static final Pattern POSTGRES_URL_READ =
            Pattern.compile("System\\.getProperty\\(\"lightningpom\\.test\\.postgresql\\.url\"\\)");
    private static final Pattern ASSUME =
            Pattern.compile("(?:Assumptions\\.)?assume(?:True|False|That|NotNull)\\s*\\(");
    private static final Pattern CONDITION_ANNOTATION =
            Pattern.compile("^\\s*@(?:[\\w.]+\\.)?(?:Enabled|Disabled)\\w*\\s*\\(", Pattern.MULTILINE);
    private static final Pattern ENV_ANNOTATION =
            Pattern.compile("^\\s*@(?:[\\w.]+\\.)?(?:Enabled|Disabled)IfEnvironment\\w*\\s*\\(", Pattern.MULTILINE);

    /** One row per (test class, family): how many sites the account claims, and what it defers to where. */
    private static final List<Row> ACCOUNT = account();

    private record Row(String test, String family, int sites, String reason) {}

    private static List<Row> account() {
        List<Row> out = new ArrayList<>();
        out.add(new Row(
                "next-asset-operations.FileTransferDomainConstraintOnMysqlTest",
                MYSQL_URL,
                1,
                "the two"
                        + " domain refusals on InnoDB, plus what the server itself reports as its registered CHECKs -"
                        + " this engine parsed those clauses without enforcing them before 8.0.16, so applying the"
                        + " migration is not the evidence; §10"));
        out.add(new Row(
                "next-platform-starter.AuditEventActionDomainConstraintOnMysqlTest",
                MYSQL_URL,
                1,
                "the"
                        + " audit vocabulary's foreign key on InnoDB since V43, asked of the server rather than read"
                        + " from the migration: a server that ran the DDL without registering the key would leave the"
                        + " chain accepting verbs nobody can look up; §10 is where the server is configured"));
        out.add(new Row(
                "next-pipeline-build.MysqlPipelineStoreTest",
                MYSQL_URL,
                1,
                "the pipeline store's own promises on InnoDB rather than on SQLite: the row lock that"
                        + " serialises two transactions on one definition, the unique index that leaves one"
                        + " active run when two are inserted at once, the fencing token that refuses the old"
                        + " owner, and the acknowledgement that closes a stage; §10 is where the server is"
                        + " configured"));
        out.add(new Row(
                "next-pipeline-build.MysqlPipelineCrossTenantStoreTest",
                MYSQL_URL,
                1,
                "the cross-tenant link lease, fencing token and immutable artifact reference are proved on InnoDB"
                        + " rather than SQLite; the real-engine gate of §10 supplies the server"));
        out.add(new Row(
                "next-contract-tests.MysqlDialectTest",
                MYSQL_URL,
                1,
                "the MySQL side of the two-vendor"
                        + " promise (its DDL, the utf8mb4_bin collation choices, how a violated unique index arrives);"
                        + " runs in the real-InnoDB gate of §10"));
        out.add(new Row(
                "next-contract-tests.PostgresDialectTest",
                POSTGRESQL_URL,
                1,
                "the PostgreSQL side of the three-vendor promise (the single terminal-state baseline, CHECK"
                        + " constraints, identity keys and audit chain on a real server); runs in the real-engine gate"
                        + " of §10"));
        out.add(new Row(
                "next-pipeline-build.MysqlPipelineStoreTckTest",
                MYSQL_URL,
                1,
                "the pipeline aggregate TCK against InnoDB: run-number allocation under the row lock, the"
                        + " one-active-run index, idempotency replay and fencing; §10 supplies the server"));
        out.add(new Row(
                "next-pipeline-build.MysqlPipelineChainStoreTckTest",
                MYSQL_URL,
                1,
                "the chain TCK against InnoDB, including the FOR UPDATE SKIP LOCKED claim path and the"
                        + " lockDownstream soft-delete filter the SQLite run first caught; §10 supplies the server"));
        out.add(
                new Row(
                        "next-pipeline-build.PostgresPipelineStoreTckTest",
                        POSTGRESQL_URL,
                        1,
                        "the pipeline aggregate TCK against PostgreSQL, so the third dialect is held to the same"
                                + " sentences as the other two rather than only to its migration gate; §10 supplies the server"));
        out.add(new Row(
                "next-pipeline-build.PostgresPipelineChainStoreTckTest",
                POSTGRESQL_URL,
                1,
                "the chain TCK against PostgreSQL, whose lockDownstream branch had no suite and had drifted"
                        + " from the SQLite statement; §10 now runs it on the push path"));
        out.add(new Row(
                "next-contract-tests.MysqlLoginThrottleTckTest",
                MYSQL_URL,
                1,
                "the throttle's own SQL on" + " InnoDB rather than on an in-memory stand-in; §10"));
        out.add(new Row(
                "next-identity-access.MysqlAccountInvitationStoreTest",
                MYSQL_URL,
                1,
                "the invitation"
                        + " table's digest unique index and conditional-UPDATE redeem on InnoDB, mirroring the SQLite"
                        + " case for case, so a secret cannot be spent twice on the engine the cluster ships on; §10"));
        out.add(new Row(
                "next-identity-access.MysqlPagedRosterTest",
                MYSQL_URL,
                1,
                "the grouped roster and membership pages on InnoDB, where COUNT(DISTINCT …),"
                        + " GROUP BY … ORDER BY MIN(…) and LIMIT ? OFFSET ? have to agree with SQLite about what"
                        + " one page is; §10"));
        out.add(new Row(
                "next-identity-access.MysqlPlatformAdminConcurrencyTest",
                MYSQL_URL,
                1,
                "two real InnoDB connections revoke different administrators concurrently; only the guard-row"
                        + " lock can prove the last administrator survives, so the SQLite witness defers this claim"
                        + " to the real-MySQL gate of §10"));
        out.add(new Row(
                "next-asset-operations.MysqlRunningCommandStoreTckTest",
                MYSQL_URL,
                1,
                "the running-command mirror TCK against a real InnoDB adapter, so the composite key and the"
                        + " set-difference delete are measured on the engine the cluster ships on; §10"));
        out.add(new Row(
                "next-asset-operations.MysqlCommandAbortStoreTckTest",
                MYSQL_URL,
                1,
                "the abort-inbox TCK against a real InnoDB adapter, so a clause only SQLite tolerates cannot"
                        + " pass for both engines; §10"));
        out.add(new Row(
                "next-asset-operations.MysqlTransferLedgerTckTest",
                MYSQL_URL,
                1,
                "the ledger TCK against a"
                        + " real second adapter, so a clause only SQLite tolerates cannot pass for both engines; §10"));
        out.add(
                new Row(
                        "next-platform-starter.MysqlAuditRecorderTckTest",
                        MYSQL_URL,
                        1,
                        "the audit chain TCK against a real InnoDB adapter, so the per-tenant head upsert (the MySQL"
                                + " branch of the sequence allocation) and the chain links are proved on the cluster engine; §10"));
        out.add(new Row(
                "next-system-config.MysqlTenantVariableStoreTckTest",
                MYSQL_URL,
                1,
                "the tenant variable TCK against a real InnoDB adapter, so the replace-keeps-createdAt upsert"
                        + " is measured on the engine the cluster ships on; §10"));
        out.add(new Row(
                "next-pipeline-build.MysqlBuildReleaseStoreTckTest",
                MYSQL_URL,
                1,
                "the release batch TCK against a real InnoDB adapter, so the cancel compare-and-set and the"
                        + " history ordering are proved on the cluster engine; §10"));
        out.add(new Row(
                "next-contract-tests.MysqlCommandBatchDispatcherTest",
                MYSQL_URL,
                1,
                "the batch dispatcher against a real InnoDB schema: two instances race to claim one lease"
                        + " and one target must still be dispatched once; §10"));
        out.add(new Row(
                "next-platform-starter.MysqlLockContentionTest",
                MYSQL_URL,
                1,
                "the two lock shapes only InnoDB has: a writer queued behind another writer's uncommitted row"
                        + " (1205) and two transactions taking the same rows in opposite order (1213), each"
                        + " repeated to completion by the retry wrapper, plus the eight-writer append whose"
                        + " sequence must have no hole; §10 supplies the server"));
        out.add(new Row(
                "next-pipeline-build.MysqlRepositoryReferenceRaceTest",
                MYSQL_URL,
                1,
                "the repository-reference race on two real"
                        + " connections - the SQLite witness serializes its writers, so only InnoDB can run the"
                        + " delete and the referring create side by side and prove the key answers; §10"));
        out.add(new Row(
                "next-platform-starter.SnapshotOrderProbeTest",
                MYSQL_URL,
                1,
                "one engine's snapshot rule," + " measured rather than asserted; §10"));
        out.add(new Row(
                "next-platform-starter.SnapshotOrderProbeTest",
                ASSUMPTION,
                1,
                "the probe additionally stands"
                        + " aside unless the session really reads REPEATABLE-READ, because its finding is about that"
                        + " isolation level and not about the adapter"));
        out.add(new Row(
                "next-identity-access.TenantInvariantChecksTest",
                MYSQL_URL,
                1,
                "six of its seven cases run"
                        + " anywhere; the seventh executes the shipped db/checks/tenant-invariants.sql against real"
                        + " InnoDB, because the file is written in MySQL's flavour and a MySQL-only function would sail"
                        + " through SQLite unnoticed (measured this round: CHAR_LENGTH has no SQLite equivalent)"
                        + "; §10 is where the server is configured"));
        out.add(new Row(
                "next-contract-tests.ClusterTransferOnMysqlTest",
                MYSQL_URL,
                1,
                "transfers through the" + " clustered assembly on InnoDB; §10's cluster reactor"));
        out.add(new Row(
                "next-identity-access.TenantMembershipOnMysqlTest",
                MYSQL_URL,
                1,
                "the membership writes" + " and their eight-round concurrency probes on InnoDB; §10"));
        out.add(new Row(
                "next-contract-tests.FileTransferContractOnMysqlTest",
                MYSQL_URL,
                1,
                "the contract book" + " on InnoDB, so the protocol is not only ever proved on SQLite; §10"));
        out.add(new Row(
                "next-contract-tests.ClusterAssemblyTest",
                ENGINE_SWITCH,
                1,
                "starts against real MySQL"
                        + " when the property is set and against SQLite otherwise, and its own javadoc says the SQLite"
                        + " run proves nothing about MySQL; §10's cluster reactor"));
        out.add(new Row(
                "next-identity-access.ClusterSessionStoreTest",
                ENGINE_SWITCH,
                1,
                "starts against real MySQL when the property is set and against SQLite otherwise; the"
                        + " cross-instance session read, logout and eviction it drives are the A-8 claim, and §10's"
                        + " cluster reactor is where the MySQL half runs"));
        out.add(new Row(
                "next-agent.DockerRealEngineTest",
                ASSUMPTION,
                3,
                "the suite needs a live Docker engine, which the default gates must not require; it runs"
                        + " under `tools/real-engines.sh docker` and the real-engines workflow, where the engine"
                        + " is a declared input rather than a machine accident. Two of the sites are the mid-flight"
                        + " socket-loss cases: each also steps aside unless the engine is reached through a unix socket"
                        + " this process can stand a cuttable front in front of"));
        out.add(new Row(
                "next-runner.SvnRealEngineTest",
                ASSUMPTION,
                1,
                "the suite starts its own svnserve and needs svn, svnadmin and svnserve on PATH; the default"
                        + " gates keep no Subversion installation, so the checkout, poll and failure-classification"
                        + " claims wait for `tools/real-engines.sh svn`"));
        out.add(new Row(
                "next-contract-tests.PipelineBuildRetryRealEngineClusterIT",
                ASSUMPTION,
                1,
                "the retry contract's split-service replacement starts a real svnserve and drives a real runner"
                        + " against the packaged cluster; the default gates have no Subversion installation, so"
                        + " it defers rather than faking the engine fault"));
        out.add(new Row(
                "next-identity-access.StandaloneAssemblyTest",
                ASSUMPTION,
                1,
                "noAlibabaBeansAreAssembled asserts a property of the standalone delivery's classpath; on the"
                        + " cluster path the same default profile runs with the cloud starters present, so the"
                        + " premise does not hold there and the case steps aside instead of failing on a"
                        + " different shape"));
        out.add(new Row(
                "next-agent.CommandRunnerTest",
                ASSUMPTION,
                2,
                "the running JVM image path, and the"
                        + " Windows-only wildcard expansion a POSIX shell performs before the process starts"));
        out.add(new Row(
                "next-agent.AgentServiceWorkerTest",
                ASSUMPTION,
                2,
                "the JAR launcher witness compiles a real main class with the JDK compiler a JRE-only run"
                        + " lacks, and the root-refusal witness only applies on POSIX because the non-root guard"
                        + " skips Windows; the supervision mechanism itself is witnessed by the scaled-constant"
                        + " restart/backoff/window cases that run on every machine"));
        out.add(new Row(
                "next-agent.ExecutionPolicyTest",
                ASSUMPTION,
                1,
                "the world-writable PATH prepend case needs POSIX mode bits; a Windows filesystem has no"
                        + " POSIX permission view, so the case steps aside there while the Windows gate exercises"
                        + " that platform's path handling"));
        out.add(new Row(
                "next-agent.FileRootsTest",
                ASSUMPTION,
                1,
                "the link cases build a symbolic link to show that a path through one is not inside the"
                        + " root; a Windows runner without the symlink privilege cannot show that shape, so the"
                        + " shared fixture steps aside instead of failing on a setup limitation"));
        out.add(new Row(
                "next-agent.FileDeleteServingTest",
                ASSUMPTION,
                1,
                "the delete-through-a-link case needs a symbolic link to prove the target outside the root"
                        + " survives; a Windows runner without the symlink privilege defers that shape rather"
                        + " than deleting through an ordinary file and calling it the same claim"));
        out.add(new Row(
                "next-agent.AgentUpgradeWorkerTest",
                ASSUMPTION,
                1,
                "the two cleanup cases share a symbolic-link pointer fixture; a Windows runner without the"
                        + " symlink privilege cannot build it, while the not-a-symlink pointer case still runs"
                        + " everywhere and the junction branch is covered by the Windows gate"));
        out.add(new Row(
                "next-common.ScriptTemplateTest",
                ASSUMPTION,
                1,
                "the injection witness runs the rendered"
                        + " body through a real /bin/sh, which a Windows build machine does not have; the structural"
                        + " quote-shape assertion in the same class runs everywhere, and this row is the shell half"));
        out.add(new Row(
                "next-runtime-io.PartialTransferTest",
                ASSUMPTION,
                1,
                "the cross-volume publish case needs"
                        + " a second filesystem, which no temporary directory guarantees on either build machine"));
        out.add(new Row(
                "next-access-gateway.ClusterConfigOnNacosTest",
                ENVIRONMENT,
                1,
                "the whole class waits"
                        + " on LIGHTNINGPOM_NACOS_ADDR being set, because a config center that is not there answers"
                        + " nothing about how the cluster reads one; the opt-in run in §10 is where this gets"
                        + " checked"));
        out.add(new Row(
                "next-access-gateway.ClusterConfigOnNacosTest",
                ASSUMPTION,
                2,
                "a live Nacos behind"
                        + " LIGHTNINGPOM_NACOS_ADDR, and the admin API's content field; deferred to the opt-in run rather"
                        + " than faked, because the answer is the same on any build machine"));
        out.add(new Row(
                "next-access-gateway.UiE2eGateTest",
                ASSUMPTION,
                1,
                "the console's browser gate boots"
                        + " a real control plane and drives headless Chrome, so it runs only under"
                        + " `-P standalone,ui-tests` where Node and a browser are declared inputs; the four default"
                        + " gates have neither"));
        out.add(new Row(
                "next-archtests.PerfRunTest",
                ASSUMPTION,
                1,
                "the JMH run is opt-in (-Dlightningpom.perf.run=true, driven by tools/perf-gate.sh): the default"
                        + " gates must not fork a JVM per benchmark. Without the property the test says so instead of"
                        + " passing as if it had measured something, and the perf gate is the run that exercises it"));
        out.add(new Row(
                "next-archtests.CloneBaselineInventoryTest",
                ASSUMPTION,
                2,
                "both tests read the CPD report the quality profile writes; the push gates run -Pquality"
                        + " validate before verify so the pair exercises the ratchet, while a test-only module"
                        + " invocation without the report steps aside and prints the command"));
        out.add(new Row(
                "next-archtests.PmdInventoryTest",
                ASSUMPTION,
                1,
                "the PMD reports are written by every module's verify phase; the standalone gate runs that phase"
                        + " before this module so the ratchet is exercised there, while a test-only invocation"
                        + " without target/pmd.xml steps aside and prints the command"));
        out.add(new Row(
                "next-archtests.SpotBugsInventoryTest",
                ASSUMPTION,
                1,
                "the SpotBugs reports are written by every module's verify phase; the standalone gate runs that"
                        + " phase before this module so the ratchet is exercised there, while a test-only"
                        + " invocation without target/spotbugsXml.xml steps aside and prints the command"));
        out.add(new Row(
                "next-archtests.AccessGatewayArtifactSmokeTest",
                ASSUMPTION,
                4,
                "the smoke starts the delivered gateway tar.gz through bin/start.sh, which needs a POSIX"
                        + " shell and the standalone archive: Windows and the cluster delivery (no SQLite driver in"
                        + " BOOT-INF/lib) step aside rather than pretending the delivered process was started; the"
                        + " default Linux/macOS standalone verify is the run that exercises it"));
        return out;
    }

    @Test
    void everyTestThatCanStepAsideIsAccountedForAndEveryEntryStillDescribesATest() throws IOException {
        Map<String, Set<String>> found = scan();
        Set<String> registered = new TreeSet<>();
        ACCOUNT.forEach(row -> registered.add(row.test()));

        Set<String> unaccounted = new TreeSet<>(found.keySet());
        unaccounted.removeAll(registered);
        assertTrue(
                unaccounted.isEmpty(),
                "these tests can decide not to run, and nothing in the tree says why"
                        + " or to which run their claim is deferred: " + unaccounted);

        Set<String> stale = new TreeSet<>(registered);
        stale.removeAll(found.keySet());
        assertTrue(
                stale.isEmpty(),
                "these rows name tests that no longer conditionally step aside - the"
                        + " account is describing a skip that does not happen, which is how §10's arithmetic starts"
                        + " lying: " + stale);
    }

    /**
     * Family and site count per class, not just the class name: an extra assumption inside a listed class is
     * the shape that moves one machine's total against another's, and a row whose family drifted (the label
     * an earlier cleanup removed, an annotation replaced by an assumption) says something no longer true about the
     * run.
     */
    @Test
    void eachRowsFamilyAndSiteCountIsWhatTheFileSays() throws IOException {
        Map<String, Set<String>> found = scan();
        List<String> drifted = new ArrayList<>();
        for (Row row : ACCOUNT) {
            if (!found.getOrDefault(row.test(), Set.of()).contains(row.family())) {
                drifted.add(row.test() + " is accounted as " + row.family() + " but the scan reads "
                        + found.get(row.test()));
                continue;
            }
            int scanned = scannedSites(row.test(), row.family());
            if (scanned != row.sites()) {
                drifted.add(row.test() + " " + row.family() + ": the account says " + row.sites()
                        + " site(s), the scan reads " + scanned);
            }
        }
        assertTrue(drifted.isEmpty(), "the account below the names has stopped matching the files: " + drifted);
    }

    /**
     * This class is only complete if the scan sees every way JUnit offers to step aside, so any conditional
     * annotation that does not name the MySQL server has to be argued in rather than escaping. Nothing uses one
     * today, which is also worth knowing: the two mechanisms in play are the property gate and the assumption.
     */
    @Test
    void thereIsNoFourthWayToStepAsideInTheTreeToday() throws IOException {
        Set<String> usingOther = new TreeSet<>();
        scan().forEach((name, families) -> {
            if (families.contains(OTHER)) {
                usingOther.add(name);
            }
        });
        assertEquals(
                Set.of(),
                usingOther,
                "these classes gate themselves by a mechanism this account has not" + " argued a place for: "
                        + usingOther);
    }

    @Test
    void theScanSeesEveryModuleAndTheWholeSet() throws IOException {
        Map<String, Set<String>> found = scan();
        Set<String> modules = new TreeSet<>();
        found.keySet().forEach(name -> modules.add(name.substring(0, name.indexOf('.'))));
        long mysql =
                ACCOUNT.stream().filter(row -> row.family().equals(MYSQL_URL)).count();
        long assumptions =
                ACCOUNT.stream().filter(row -> row.family().equals(ASSUMPTION)).count();
        System.out.println("[conditional] classes=" + found.size() + " modules=" + modules + " rows=" + ACCOUNT.size()
                + " mysqlUrl=" + mysql + " assumption=" + assumptions);

        assertTrue(
                found.size() >= 11,
                "the walk found " + found.size() + " conditionally-executed test"
                        + " classes, below the floor of 11 - the walk is not reaching the test sources, and an empty"
                        + " scan would otherwise report a clean account");
        assertTrue(
                modules.size() >= 4,
                "the walk only reached " + modules + "; the skips are spread across"
                        + " more modules than that, so the instrument is reading the wrong directory");
        assertEquals(
                51,
                ACCOUNT.size(),
                "the account has " + ACCOUNT.size() + " rows; the set it describes is"
                        + " re-counted from the tree, so a row added or dropped has to be argued, not tallied");
        assertEquals(
                25,
                mysql,
                "the MySQL-gated set moved, and §10's inventory sentence moves with it - that"
                        + " sentence is re-counted from a gate log, so this row is the reminder to go read one");
        assertEquals(
                20,
                assumptions,
                "the assumption-gated set moved; this is the family that explains why two"
                        + " build machines report different totals for the same tree");
    }

    /**
     * 15 -> 16 -> 17 and 9 -> 10 -> 11 on 2026-11-07, and the argument each time is the row itself
     * rather than the tally:
     * {@code MysqlCommandAbortStoreTckTest} is gated on the same system property as the ledger TCK it
     * copies, so it genuinely can step aside, and a row that says which run its claim is deferred to
     * is the only place an operator learns that the InnoDB side exists at all. §10's per-class counts
     * moved with it and were re-read from a gate log, not from this sentence.
     *
     * <p>20 -> 21 and 12 -> 13 on 2026-11-13: {@code MysqlAccountInvitationStoreTest} mirrors the SQLite
     * invitation claims on InnoDB, gated on the same property as the throttle TCK beside it. The review
     * of 2026-11-12 named the missing second engine as a finding; the row is the argument, and §10's
     * inventory sentence moves with the next gate log.
     *
     * <p>21 -> 22 on 2026-11-13: {@code ClusterSessionStoreTest} switches engines the way
     * {@code ClusterAssemblyTest} does, because the cross-instance session read A-8 ships has to be measured on
     * the engine the cluster actually uses whenever a server is supplied; its SQLite run still proves the wiring
     * in the default reactor, so the row is a skip argument rather than a guarantee of coverage.
     *
     * <p>23 -> 24 on 2026-11-15: {@code MysqlPagedRosterTest} measures the grouped member and membership pages
     * on InnoDB, gated on the same property; the SQLite cases beside it cannot tell a dialect slip in
     * {@code COUNT(DISTINCT …)} or {@code GROUP BY … ORDER BY MIN(…)} from a correct page.
     *
     * <p>24 -> 25 and 15 -> 16 on 2026-11-17: {@code MysqlCommandBatchDispatcherTest} races two dispatchers
     * for one batch lease on a real InnoDB schema; the SQLite case cannot show whether the conditional claim
     * is atomic under MySQL.
     *
     * <p>25 -> 26 and 6 -> 7 on 2026-11-18: {@code AgentServiceWorkerTest} steps aside twice — the JAR
     * launcher witness needs the JDK compiler to build a real main class, and the root-refusal witness is
     * POSIX-only because the non-root guard skips Windows. The restart/backoff/crash-window mechanism is proved
     * by the scaled-constant cases that run everywhere, so these two assumptions defer environment-specific
     * witnesses, not the supervision claim itself.
     *
     * <p>27 -> 28 and 8 -> 9 on 2026-11-19: {@code PerfRunTest} steps aside unless
     * {@code -Dlightningpom.perf.run=true}; the forked JMH run belongs to {@code tools/perf-gate.sh}, and the default
     * gates must not pay a JVM per benchmark.
     *
     * <p>26 -> 27 and 7 -> 8 on 2026-11-19: {@code CloneBaselineInventoryTest} steps aside twice when
     * {@code target/cpd.xml} is absent. The report is written by the opt-in {@code quality} profile, and the
     * four push gates do not run it; the two tests print the command instead of passing vacuously, and the
     * quality run is the one that exercises the ratchet against the registered baseline.
     *
     * <p>31 -> 32 and 9 -> 10 on 2026-11-23: {@code AccessGatewayArtifactSmokeTest} starts the delivered
     * gateway tar.gz, so it steps aside on Windows (no POSIX shell) and for the cluster archive (no
     * SQLite driver, so its start needs MySQL); the standalone Linux/macOS verify is the run that starts the
     * delivered process. The same change taught this scanner to read {@code assumeFalse}, which it had been
     * missing while claiming to count every {@code Assumptions} call.
     *
     * <p>34 -> 35 and 21 -> 22 on 2026-11-30: {@code MysqlPipelineCrossTenantStoreTest} proves the
     * cross-tenant link lease, fencing token and immutable artifact reference on InnoDB. The SQLite
     * witness beside it cannot prove Connector/J contention or the clustered foreign keys; §10 supplies
     * the server for this class.
     *
     * <p>35 -> 37 and 10 -> 12 on 2026-12-02: the two real-engine suites the backlog named. {@code
     * DockerRealEngineTest} needs a live daemon and is opted in with {@code -Dlightningpom.test.docker=true};
     * {@code SvnRealEngineTest} starts its own svnserve and needs the Subversion client tools on PATH. Both
     * assertions are the visible handoff to {@code tools/real-engines.sh}, not a way to pass without measuring.
     *
     * <p>The same day, {@code DockerRealEngineTest}'s own site count moved 1 -> 3: it gained the mid-flight
     * socket-loss cases the backlog named (a build and an exec cut off halfway), and each carries its own
     * assumption. The fault is injected in front of a live engine through its unix socket, so a machine whose
     * engine is not reached that way defers the claim instead of pretending the cable was cut. No row was added
     * or dropped - one class now steps aside for three reasons rather than one.
     *
     * <p>38 -> 39 and 13 -> 14 on 2026-12-02: {@code StandaloneAssemblyTest} gained one assumption. The 39
     * standalone-delivery suites now also run on the cluster classpath, where the assembled graph includes
     * Alibaba's auto-configurations by construction; the claim that a shipped standalone artifact carries none
     * is about that artifact's classpath, so on this path it is a premise that does not hold and the case
     * defers rather than reporting a failure that belongs to a different shape.
     *
     * <p>39 -> 40 and 22 -> 23 on 2026-12-03: {@code MysqlLockContentionTest} joins the account. The SQLite
     * write-lock suite beside it runs in the default gate, but a row lock wait and a deadlock are shapes only
     * InnoDB produces: one writer queued behind another's uncommitted update, and two transactions each holding
     * what the other wants. Both claims are about the cluster engine, so the class steps aside until §10 supplies
     * the server - and the accounting moves with it rather than being tallied by hand.
     *
     * <p>37 -> 38 and 12 -> 13 on 2026-12-02: {@code PipelineBuildRetryRealEngineTest} joins the account. It
     * runs the shipped runner against a real control plane over a real svnserve, so it steps aside unless the
     * Subversion tools are on PATH; the whole point is a real engine failure, and a machine without one cannot
     * reproduce it honestly.
     *
     * <p>51 -> 52 and 20 -> 21: {@code PipelineBuildRetryRealEngineClusterIT} is the split-service replacement
     * for the same real-engine retry claim; it drives the packaged cluster over the same real svnserve and
     * keeps the same assumption, so it joins the account rather than hiding behind the old class's row.
     *
     * <p>52 -> 51 and 21 -> 20: the old single-context {@code PipelineBuildRetryRealEngineTest} retired once
     * the cluster replacement carried the claim, taking its assumption-gated row with it; the remaining row
     * is the one that actually runs in the split gates.
     *
     * <p>41 -> 45 and 14 -> 18 on 2026-12-13: the Windows gate. Four agent suites gained one assumption each,
     * and each is a shape a Windows filesystem may not be able to show - a world-writable directory and three
     * symbolic-link fixtures. Their claims still run on the Linux/macOS gates; on Windows the cases step aside
     * visibly rather than turning a setup limitation into a red. The gate itself is
     * {@code .github/workflows/windows.yml}.
     *
     * <p>45 -> 49 and 23 -> 25 on 2026-12-14: the pipeline conformance suites. {@code PipelineStoreTck} and
     * {@code PipelineChainStoreTck} are run against InnoDB and PostgreSQL in addition to SQLite, because the
     * chain store's soft-delete divergence between those dialects was invisible while only the standalone
     * fixture was asked. The PostgreSQL pair also moves the real-engine claim from the weekly cron onto the
     * push path; §10 supplies both servers.
     */
    private static Map<String, Set<String>> scan() throws IOException {
        Map<String, Set<String>> out = new TreeMap<>();
        testSources().forEach((name, text) -> {
            Set<String> families = new TreeSet<>();
            if (count(text, URL_ANNOTATION) > 0) {
                families.add(MYSQL_URL);
            }
            if (count(text, POSTGRES_URL_ANNOTATION) > 0) {
                families.add(POSTGRESQL_URL);
            }
            if (count(text, URL_READ) > 0 && count(text, URL_ANNOTATION) == 0) {
                families.add(ENGINE_SWITCH);
            }
            if (count(text, POSTGRES_URL_READ) > 0 && count(text, POSTGRES_URL_ANNOTATION) == 0) {
                families.add(ENGINE_SWITCH);
            }
            if (count(text, ASSUME) > 0) {
                families.add(ASSUMPTION);
            }
            if (count(text, ENV_ANNOTATION) > 0) {
                families.add(ENVIRONMENT);
            }
            if (count(text, CONDITION_ANNOTATION)
                    > count(text, URL_ANNOTATION)
                            + count(text, POSTGRES_URL_ANNOTATION)
                            + count(text, ENV_ANNOTATION)) {
                families.add(OTHER);
            }
            if (!families.isEmpty()) {
                out.put(name, families);
            }
        });
        return out;
    }

    private static int scannedSites(String name, String family) {
        String text = testSources().get(name);
        assertTrue(text != null, name + " is not in the walked test sources");
        if (family.equals(MYSQL_URL)) {
            return count(text, URL_ANNOTATION);
        }
        if (family.equals(POSTGRESQL_URL)) {
            return count(text, POSTGRES_URL_ANNOTATION);
        }
        if (family.equals(ENGINE_SWITCH)) {
            return count(text, URL_READ);
        }
        if (family.equals(ASSUMPTION)) {
            return count(text, ASSUME);
        }
        if (family.equals(ENVIRONMENT)) {
            return count(text, ENV_ANNOTATION);
        }
        return count(text, CONDITION_ANNOTATION);
    }

    private static int count(String text, Pattern pattern) {
        return (int) pattern.matcher(text).results().count();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + path, unreadable);
        }
    }
    /** Every test source under each module's {@code src/test/java}, keyed by {@code module.ClassName}. */
    private static Map<String, String> testSources() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        Map<String, String> files = new TreeMap<>();
        try (var modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).toList()) {
                Path tests = module.resolve("src").resolve("test").resolve("java");
                if (!Files.isDirectory(tests)) {
                    continue;
                }
                String artifact = module.getFileName().toString();
                try (var walk = Files.walk(tests)) {
                    walk.filter(path -> path.getFileName().toString().endsWith(".java"))
                            .forEach(path -> files.put(
                                    artifact + "."
                                            + path.getFileName().toString().replace(".java", ""),
                                    read(path)));
                }
            }
        } catch (IOException unreadable) {
            throw new IllegalStateException("cannot walk the test sources from " + root, unreadable);
        }
        assertTrue(
                files.size() >= 100,
                "the walk found " + files.size() + " test sources - it is reading the"
                        + " wrong directory, and an empty scan would otherwise report a clean account");
        return files;
    }
}
