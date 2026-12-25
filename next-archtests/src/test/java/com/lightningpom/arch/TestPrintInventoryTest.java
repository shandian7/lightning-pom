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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * {@code System.out} in test sources is either an instrument or an accident, and the two must be
 * distinguishable by construction. The instrument kind is real here: the handoff ledger reads its
 * gate prints ({@code [Tnn-tag] ...} lines) back as measurements, so a large share of the test
 * suites print on purpose. The accident kind is the danger — a stray print inside a loop of a
 * thousand-round race test floods the gate log until the real readings drown, and a print standing
 * where an assertion belongs turns a check into commentary. So the rule names every file that may
 * print, with a reason, and asserts both directions: a print outside the named files fails, and a
 * named file whose prints are all gone fails too, because at that point its reservation note is the
 * lie. A floor below the tree-wide count catches a broken ruler, the same way the other inventories do.
 */
class TestPrintInventoryTest {

    private static final Pattern PRINT = Pattern.compile("System\\.(out|err)\\.print");

    /**
     * Floors for the measuring instrument, so a broken scan cannot pass as a clean contract. Measured
     * against this tree when the rule landed: the named files hold all of the prints. The floor names
     * a broken ruler, not today's count.
     */
    private static final int PRINT_FLOOR = 50;

    /**
     * Every file allowed to print, each with the reason it is an instrument rather than an accident.
     * Keyed by repo-root relative path, so a file that moves re-earns its place.
     */
    private static final Map<String, String> ALLOWED = new LinkedHashMap<>();

    static {
        put(
                "next-agent",
                "src/test/java/com/lightningpom/agent/exec/ProbeProcesses.java",
                "the harness's own output is the cargo: leave-holder prints four bytes to stdout so a"
                        + " grandchild-held pipe has real bytes in flight, which is what the runner's"
                        + " outputIncomplete witness counts");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/PermissionScopeInventoryTest.java",
                "gate print: the ScopedValue boundary check prints production violations and the test"
                        + " fixture-call floor so a broken walk cannot look like a clean boundary");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/AdapterConformanceInventoryTest.java",
                "gate print: the TCK suites found, for the ledger's conformance row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/AuditActionVocabularyInventoryTest.java",
                "gate print: the audit action vocabulary size");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/BoundedColumnInventoryTest.java",
                "gate prints: the column bound inventory across both dialects");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ConditionalTestInventoryTest.java",
                "gate print: which conditional classes were found, for the ledger's skip row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/BundleSizeInventoryTest.java",
                "gate print: the committed console bundle's size against its ceiling and floor");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/RowScopeInventoryTest.java",
                "gate print: the row-scope classification counts, for the ledger's row-scope row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/TimeSourceInventoryTest.java",
                "gate print: the direct Instant.now() counts per module, for the ledger's time-source row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ExceptionSwallowInventoryTest.java",
                "gate print: the wide-catch counts per module, for the ledger's wide-catch row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/StartupPhaseInventoryTest.java",
                "gate print: the ordered startup runners, for the ledger's startup-phase row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ActionCatalogInventoryTest.java",
                "gate print: the action catalog shape and table counts, for the ledger's action-catalog row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/CloneBaselineInventoryTest.java",
                "gate prints: the duplication counts the ratchet compares, and the baseline it rewrote");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ConstraintIndexInventoryTest.java",
                "gate print: index counts per dialect, for the ledger's schema row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ContractBaselineInventoryTest.java",
                "gate prints: the contract surface counts, its digest, and the line the update script writes");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ErrorCodeCarrierInventoryTest.java",
                "gate print: error code vocabulary size, for the ledger's error row");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/HotPathInventoryTest.java",
                "gate print: the hot-path registry's counts, so the ledger can quote them");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/LedgerStateVocabularyInventoryTest.java",
                "gate print: ledger state vocabulary size");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/MsgTypeReaderInventoryTest.java",
                "gate print: discriminator readers on both ends");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/MonitorBlockingInventoryTest.java",
                "gate print: the monitor-blocking inventory the ledger's thread-pinning row quotes");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/OpsSurfaceInventoryTest.java",
                "gate print: the ops surface inventory");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/PortMethodWiringInventoryTest.java",
                "gate print: port-to-bean wiring counts");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/RefusalCoverageInventoryTest.java",
                "gate print: refusal types against handler coverage");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ReplayInventoryTest.java",
                "gate print: how many GET routes are replayed and how many are pending with a reason");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/ResourceLifecycleInventoryTest.java",
                "gate prints: the lifecycle registry's coverage reading and the lifecycle gap list");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/RowTextWidthInventoryTest.java",
                "gate prints: row width bounds, for the ledger's width rows");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/TenantScopeInventoryTest.java",
                "gate prints: tenant-scoped statement counts, for the ledger's isolation rows");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/TestClassCoverageInventoryTest.java",
                "gate print: test classes selected by the two full delivery gates");
        put(
                "next-archtests",
                "src/test/java/com/lightningpom/arch/UseCaseAuthorizationInventoryTest.java",
                "gate print: use case authorization coverage");
        put(
                "next-access-gateway",
                "src/test/java/com/lightningpom/gateway/controlplane/ClusterConfigOnNacosTest.java",
                "error-path notice: @AfterAll reports a shared Nacos namespace it could not restore, "
                        + "never a success-path print");
        put(
                "next-contract-tests",
                "src/test/java/com/lightningpom/asset/controlplane/ClusterTransferOnMysqlTest.java",
                "gate print: the prune rounds the ledger's transfer row quotes");
        put(
                "next-identity-access",
                "src/test/java/com/lightningpom/identity/controlplane/TenantMembershipOnMysqlTest.java",
                "gate prints: the race rounds the ledger's tenancy rows quote");
        put(
                "next-pipeline-build",
                "src/test/java/com/lightningpom/pipeline/controlplane/controller/ApiExceptionHandlerRefusalMatrixTest.java",
                "gate print: the refusal matrix row");
        put(
                "next-pipeline-build",
                "src/test/java/com/lightningpom/pipeline/controlplane/controller/CsrfSurfaceTest.java",
                "gate print: the csrf surface row");
        put(
                "next-platform-starter",
                "src/test/java/com/lightningpom/platform/infra/jdbc/DeploymentPrivilegesInventoryTest.java",
                "gate print: the deployment privilege grants row");
        put(
                "next-platform-starter",
                "src/test/java/com/lightningpom/platform/infra/jdbc/SchemaParityTest.java",
                "gate print: the migration parity row");
        put(
                "next-identity-access",
                "src/test/java/com/lightningpom/identity/infra/jdbc/TenantInvariantChecksTest.java",
                "gate prints: the tenant invariant readings the ledger quotes");
        put(
                "next-platform-starter",
                "src/test/java/com/lightningpom/platform/infra/jdbc/tx/SnapshotOrderProbeTest.java",
                "gate prints: the isolation probe readings, including the contention races");
        put(
                "next-runner",
                "src/test/java/com/lightningpom/runner/Sleeper.java",
                "the harness's own output is the cargo: the child helper prints its descendant's pid so"
                        + " the build-process sweep test can witness that the whole tree, not just the"
                        + " direct child, was reaped");
        put(
                "next-common",
                "src/test/java/com/lightningpom/session/FileTransferFramesTest.java",
                "gate print: the widest permitted ack row");
        put(
                "next-aigc",
                "src/test/java/com/lightningpom/ai/core/kb/KbEmbeddingBenchmarkTest.java",
                "benchmark print: the 1k/10k chunk vector-scan latency the C2 acceptance record quotes");
    }

    private static void put(String module, String tail, String reason) {
        ALLOWED.put(module + "/" + tail, reason);
    }

    @Test
    void onlyTheNamedInstrumentsPrint() throws IOException {
        Map<Path, Integer> printed = new LinkedHashMap<>();
        List<Path> roots = repoRoots();
        Path repoRoot = roots.stream()
                .filter(root -> Files.isDirectory(root.resolve("next-archtests")))
                .findFirst()
                .orElse(roots.getFirst());
        for (Path root : roots) {
            for (Path source : testSources(root)) {
                if (printed.containsKey(source.toAbsolutePath().normalize())) {
                    continue;
                }
                int count = (int) PRINT.matcher(stripComments(Files.readString(source)))
                        .results()
                        .count();
                if (count > 0) {
                    printed.put(source.toAbsolutePath().normalize(), count);
                }
            }
        }

        Map<String, Integer> byRepoPath = new LinkedHashMap<>();
        printed.forEach((source, count) ->
                byRepoPath.put(repoRoot.relativize(source).toString().replace('\\', '/'), count));

        List<String> accidents = byRepoPath.keySet().stream()
                .filter(path -> !ALLOWED.containsKey(path))
                .toList();
        assertTrue(
                accidents.isEmpty(),
                "test files printing outside the named instruments (add a reason here, or stop printing): "
                        + accidents);

        List<String> emptyReservations = ALLOWED.keySet().stream()
                .filter(allowed -> !byRepoPath.containsKey(allowed))
                .toList();
        assertTrue(
                emptyReservations.isEmpty(),
                "files reserved as instruments that no longer print anything (drop the reservation): "
                        + emptyReservations);

        int total = byRepoPath.values().stream().mapToInt(Integer::intValue).sum();
        assertTrue(
                total >= PRINT_FLOOR,
                "the scan found " + total + " prints, below the broken-ruler floor of " + PRINT_FLOOR
                        + ": the ruler, not the tree, is wrong");
    }

    /**
     * Comments are cut before the scan, because a mention of a print in prose is not a print: the
     * first run of this rule was fooled by its own mutation sitting inside a {@code //} line, which
     * said more about the ruler than about the tree. Line comments and javadoc lines go; the cut at
     * {@code //} may clip a string literal containing it, which costs a false negative only if that
     * literal also spells {@code System.out.print} — a shape nobody writes.
     */
    private static String stripComments(String source) {
        StringBuilder stripped = new StringBuilder(source.length());
        for (String line : source.split("\\R", -1)) {
            String trimmed = line.strip();
            if (trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
                stripped.append('\n');
                continue;
            }
            int comment = line.indexOf("//");
            stripped.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        return stripped.toString();
    }

    /**
     * A full gate runs this from the repository root, an isolated run from the archtests module
     * itself, and both must see the same tree. Walking this directory's parent is only correct while
     * this directory is a module: from the repository root the parent holds sibling projects whose
     * test sources are nobody's to judge here.
     */
    private static List<Path> repoRoots() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return List.of(here);
        }
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        return roots.stream().filter(Files::isDirectory).toList();
    }

    private static List<Path> testSources(Path root) {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            modules.filter(Files::isDirectory)
                    .map(module -> module.resolve("src").resolve("test").resolve("java"))
                    .filter(Files::isDirectory)
                    .forEach(dir -> collect(dir, sources));
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot walk " + root, unreadable);
        }
        return sources;
    }

    private static void collect(Path dir, List<Path> into) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(path -> path.toString().endsWith(".java")).forEach(into::add);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot walk " + dir, unreadable);
        }
    }
}
