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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.system.PackageCompatibility;
import com.lightningpom.protocol.ProtocolVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

/**
 * The delivery shape: what the three distribution archives actually contain.
 *
 * <p>This class exists because a green build turned out not to mean the delivery was right. Three
 * accidents in the round that introduced {@code next-dist} were all invisible to every assertion the
 * reactor had: an agent archive whose {@code app/lib/} held a duplicate of the agent jar and none of
 * the companion jars its own manifest names (28 today); the same directory at 67 entries, 39 of them Spring, once a
 * wildcard exclusion was dropped; and five launch files that never reached a commit at all because
 * {@code .gitignore} ignores {@code dist/}. Assembly answers a missing fileSet directory with a
 * warning and carries on, so "the archive was produced" is the weakest available claim.
 *
 * <p>What is checked here is the exploded layout the same assembly invocation writes next to the
 * {@code tar.gz} - names, counts, executable bits, and the manifest-to-directory pairing - plus the
 * shipped archive's own entry names and timestamps. Since the recheck pass was added, the same descriptors run
 * a second time under a {@code -recheck} name, and the two archives are compared byte for byte: the
 * fields that drift across machines (gzip header, entry ownership, optional fields) are asserted
 * directly as well, so a recipe that starts depending on the clock or the build host reddens here.
 * Cross-directory equality over separate Maven invocations remains the measured experiment recorded
 * in HANDOFF §10; the unpacked run recorded there starts both packaged processes and dispatches a
 * real command.
 *
 * <p>Reaching these claims requires the matrix module to have been built by the same invocation, so
 * the command is {@code mvn -pl :next-archtests -am verify} (see the note in {@code next-dist/pom.xml}
 * for why an earlier phase cannot work).
 */
class PackagedDeliveryConformanceTest {

    private static final Pattern MVN_TOKEN = Pattern.compile("\\bmvn\\b");

    /** The three things an operator is allowed to find at the top of an archive, nothing else. */
    private static final List<String> ARCHIVE_ROOT = List.of("bin", "current", "releases");

    /** The eight Spring services that replaced the single control-plane archive at the split. */
    private static final List<String> SERVICES = List.of(
            "access-gateway",
            "identity-access",
            "asset-operations",
            "pipeline-build",
            "aigc",
            "observability",
            "system-config",
            "audit-service");

    private static final List<String> COMPONENTS =
            Stream.concat(SERVICES.stream(), Stream.of("agent", "runner")).toList();

    @Test
    void everyArchiveWasBuiltByThisInvocation() throws IOException {
        for (String component : COMPONENTS) {
            Path exploded = explodedRoot(component);
            Path tarball = matrixTarget().resolve(archiveName(component) + ".tar.gz");
            assertTrue(
                    Files.isDirectory(exploded),
                    "no exploded " + component + " layout under "
                            + matrixTarget() + " - this class checks what assembly just wrote, so run "
                            + "`mvn -pl :next-archtests -am verify`; the archives are build output, never committed");
            assertTrue(
                    Files.isRegularFile(tarball),
                    "the exploded directory is there but the shipped "
                            + tarball.getFileName() + " is not - assembly emitted one format, so the deliverable"
                            + " and the thing a test can read have come apart");
        }
    }

    @Test
    void anArchiveCarriesVersionBinAppAndNothingElse() throws IOException {
        for (String component : COMPONENTS) {
            List<String> top = children(archiveTop(component));
            assertEquals(
                    ARCHIVE_ROOT,
                    top,
                    "the " + component + " archive grew or lost a top-level entry."
                            + " A web/ directory would mean the frontend stopped riding inside the jar,"
                            + " and a conf/ directory would mean this delivery has configuration an operator"
                            + " edits, which today it does not - everything is a flag or an environment variable");
        }
    }

    /** The delivered service name and the module that builds it do not always spell alike: the AI knowledge
     * base ships as {@code next-aigc}. */
    private static String moduleJar(String component) {
        return "next-" + (component.equals("aigc") ? "aigc" : component) + ".jar";
    }

    @Test
    void theControlPlaneArchiveCarriesOneJarAndItIsTheExecutableOne() throws IOException {
        for (String component : SERVICES) {
            List<String> app = children(explodedRoot(component).resolve("app"));
            assertEquals(
                    1,
                    app.size(),
                    "app/ of " + component + " holds " + app + " - exactly one jar belongs here. The plain"
                            + " next-" + component + " jar has no Main-Class, so a second entry is a file that"
                            + " starts with an error and looks like a packaging mistake; anything else in here is"
                            + " a dependency that the executable jar already carries in its own BOOT-INF/lib");
            String jar = app.getFirst();
            assertEquals(
                    moduleJar(component),
                    jar,
                    "the one jar in app/ of " + component + " is " + jar + ", which is not the executable"
                            + " artifact this delivery claims to ship");
        }
    }

    /**
     * The control-plane half of the lesson the agent archive already learned above: what the delivery
     * carries is a claim about starting, not about building. Measured 2026-11-15 on the delivered
     * standalone tar.gz - the exec jar held no sshd and no logback provider, because next-control-plane
     * declared both at test scope and a direct declaration wins Maven's nearest-wins mediation over the
     * adapters bundle's transitive compile scope. Every gate stayed green, since the reactor classpath
     * carries test scope; the packaged jar died instantiating {@code assetFileGateway} with
     * {@code NoClassDefFoundError: org/apache/sshd/sftp/common/SftpException}, and with no logging
     * provider it could not even print that - it exited 1 after three SLF4J warnings. Both deliveries
     * need these five, so the claim is profile-independent.
     */
    @Test
    void thePackagedControlPlaneCarriesTheLibrariesItNeedsToStart() throws IOException {
        for (String component : SERVICES) {
            Path jar = explodedRoot(component)
                    .resolve("app")
                    .resolve(children(explodedRoot(component).resolve("app")).getFirst());
            List<String> libs;
            try (JarFile packed = new JarFile(jar.toFile())) {
                libs = packed.stream()
                        .map(JarEntry::getName)
                        .filter(name -> name.startsWith("BOOT-INF/lib/") && name.endsWith(".jar"))
                        .map(name -> name.substring("BOOT-INF/lib/".length()))
                        .toList();
            }
            List<String> required = new ArrayList<>(List.of("logback-classic", "logback-core"));
            if (component.equals("asset-operations")) {
                // MinaSftpFileGateway lives in this service; its MINA dependency is compile runtime only here.
                required.addAll(List.of("sshd-core", "sshd-common", "sshd-sftp"));
            }
            for (String lib : required) {
                assertTrue(
                        libs.stream().anyMatch(name -> name.startsWith(lib + "-")),
                        "the packaged " + component + " carries no " + lib + " among its " + libs.size()
                                + " BOOT-INF/lib jars. logback is the provider without which Boot cannot even"
                                + " report a startup failure; the sshd trio is what AssetConfiguration's"
                                + " MinaSftpFileGateway instantiates. A test-scope declaration shadows the"
                                + " transitive compile scope and disarms the artifact while every gate stays green"
                                + " - declare these at runtime");
            }
        }
    }

    @Test
    void theOperatorInterfaceShipsInsideThePackagedJar() throws IOException {
        Path jar = explodedRoot("access-gateway")
                .resolve("app")
                .resolve(children(explodedRoot("access-gateway").resolve("app")).getFirst());
        try (JarFile packed = new JarFile(jar.toFile())) {
            JarEntry shell = packed.getJarEntry("BOOT-INF/classes/static/index.html");
            assertNotNull(
                    shell,
                    "the packaged control plane has no static/index.html - the operator"
                            + " interface is documented as riding inside this jar, so this is a delivery"
                            + " that ships an API with no page and no failing test to say so");
            String text;
            try (InputStream in = packed.getInputStream(shell)) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertTrue(
                    text.contains("lightningpom-shell"),
                    "index.html is in the jar but is not the shell"
                            + " the control-plane tests recognize - the file that ships and the file that is"
                            + " asserted over have come apart");
        }
    }

    /**
     * The derivative gap (2026-11-12): a package built without {@code clean} used to carry the previous
     * build's bundle beside the new one, because nothing compared the jar's assets with the graph the
     * shell actually references. Every gate runs {@code clean}, so this was invisible until it was written
     * down. Reachability - not a count - is the claim: an unreferenced asset is a stale artifact.
     */
    @Test
    void thePackagedSlotCarriesNoStaleBundle() throws IOException {
        Path jar = explodedRoot("access-gateway")
                .resolve("app")
                .resolve(children(explodedRoot("access-gateway").resolve("app")).getFirst());
        try (JarFile packed = new JarFile(jar.toFile())) {
            String prefix = "BOOT-INF/classes/static/";
            Map<String, String> assets = new TreeMap<>();
            for (JarEntry entry : packed.stream().toList()) {
                String name = entry.getName();
                if (!entry.isDirectory() && name.startsWith(prefix + "assets/")) {
                    try (InputStream in = packed.getInputStream(entry)) {
                        assets.put(
                                name.substring((prefix + "assets/").length()),
                                new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
            assertTrue(
                    assets.size() >= 2,
                    "the packaged slot holds " + assets.keySet()
                            + " - fewer assets than a shell and a bundle means the reader is looking at the wrong"
                            + " jar, not that the slot is clean");

            JarEntry shell = packed.getJarEntry(prefix + "index.html");
            assertNotNull(shell, "no packaged index.html to start the reachability walk from");
            String index;
            try (InputStream in = packed.getInputStream(shell)) {
                index = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }

            Set<String> reachable = new LinkedHashSet<>();
            assets.keySet().stream().filter(index::contains).forEach(reachable::add);
            boolean grew = true;
            while (grew) {
                grew = false;
                for (String name : List.copyOf(reachable)) {
                    String content = assets.getOrDefault(name, "");
                    for (String candidate : assets.keySet()) {
                        if (!reachable.contains(candidate) && content.contains(candidate)) {
                            reachable.add(candidate);
                            grew = true;
                        }
                    }
                }
            }
            Set<String> stale = new TreeSet<>(assets.keySet());
            stale.removeAll(reachable);
            assertTrue(
                    stale.isEmpty(),
                    "the packaged slot carries assets nothing references: " + stale
                            + "\nreachable: " + reachable + "\nthis is the shape a build without `clean` leaves"
                            + " behind, and every default gate hides it by cleaning first");
        }
    }

    @Test
    void theAgentArchiveCarriesExactlyWhatItsManifestNames() throws IOException {
        Path agentHome = explodedRoot("agent").resolve("app");
        List<String> app = children(agentHome);
        List<String> heads = app.stream().filter(name -> !name.equals("lib")).toList();
        assertEquals(1, heads.size(), "app/ holds " + heads + " besides lib/ - one agent jar belongs here");
        String jarName = heads.getFirst();
        assertTrue(
                jarName.startsWith("next-agent") && jarName.endsWith(".jar"),
                "the agent jar in app/ is named " + jarName);
        assertFalse(
                children(agentHome.resolve("lib")).contains(jarName),
                "app/lib/ contains a second copy of " + jarName + " - the manifest never names it, so"
                        + " it is dead weight that reads like a classpath entry and was part of the"
                        + " first version of this descriptor");

        List<String> named;
        try (JarFile packed = new JarFile(agentHome.resolve(jarName).toFile())) {
            String value = packed.getManifest().getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            assertNotNull(
                    value,
                    "the packaged agent jar names no Class-Path - `java -jar` would then"
                            + " fail with NoClassDefFoundError, which is the accident HANDOFF §10 recorded"
                            + " before the manifest was written at all");
            named = new ArrayList<>(Arrays.asList(value.trim().split("\\s+")));
            // The pairing is about the set, not the order the resolver happened to write them in.
            Collections.sort(named);
        }
        List<String> onDisk = children(agentHome.resolve("lib")).stream()
                .map(name -> "lib/" + name)
                .toList();
        assertEquals(
                named,
                onDisk,
                "the manifest and app/lib/ disagree: manifest names " + named
                        + ", directory holds " + onDisk + ". Missing entries mean an agent that starts and then"
                        + " throws; extra ones mean the machine is being handed jars nothing loaded - the two"
                        + " shapes this round actually produced, in that order");
        assertTrue(
                named.size() >= 2,
                "only " + named + " is named, and the agent is not a single-jar"
                        + " program - a one-entry classpath here means the closure stopped being resolved");
    }

    @Test
    void theLaunchScriptsAreExecutableAndNeverReachForMaven() throws IOException {
        for (String component : COMPONENTS) {
            Path bin = explodedRoot(component).resolve("bin");
            String name = "lightningpom-" + component;
            // The agent carries two pieces of data besides its unit and scripts: the polkit rule that lets its
            // own account restart it without sudo, and the drop-in that then makes NoNewPrivileges possible.
            List<String> expected = component.equals("agent")
                    ? List.of(
                            "50-lightningpom-agent.rules",
                            name + ".service",
                            name + ".xml",
                            "no-new-privileges.conf",
                            "start.sh",
                            "stop.sh")
                    : List.of(name + ".service", name + ".xml", "start.sh", "stop.sh");
            assertEquals(expected, children(bin), "bin/ of the " + component + " archive holds " + children(bin));
            for (String script : List.of("start.sh", "stop.sh")) {
                Path file = bin.resolve(script);
                assertTrue(
                        Files.isExecutable(file),
                        "bin/" + script + " is not executable in the"
                                + " " + component + " archive - assembly drops the fileMode quietly, and an"
                                + " operator's first act on a new machine would be a permission error"
                                + " indistinguishable from a broken build");
                List<String> calls = new ArrayList<>();
                Matcher matcher = MVN_TOKEN.matcher(Files.readString(file));
                while (matcher.find()) {
                    calls.add(matcher.group());
                }
                assertTrue(
                        calls.isEmpty(),
                        "bin/" + script + " invokes mvn (" + calls
                                + ") - this delivery is documented as needing a Java and nothing else, and a"
                                + " script that shells out to Maven would fail on every customer machine that"
                                + " has no build toolchain");
            }
            for (String definition : List.of(name + ".service", name + ".xml")) {
                Path file = bin.resolve(definition);
                assertFalse(
                        Files.isExecutable(file),
                        "bin/" + definition + " is executable - service"
                                + " definitions are data, and 0755 on a unit file invites an operator to run it");
                List<String> calls = new ArrayList<>();
                Matcher matcher = MVN_TOKEN.matcher(Files.readString(file));
                while (matcher.find()) {
                    calls.add(matcher.group());
                }
                assertTrue(calls.isEmpty(), "bin/" + definition + " invokes mvn (" + calls + ")");
            }
        }
    }

    /**
     * The launch script and the packaged artifact have to agree on the jar's name.
     *
     * <p>This is a real accident that shipped. An earlier rename moved the staged jars to stable names
     * ({@code next-control-plane.jar}, {@code next-runner.jar}, {@code next-agent.jar}) and updated the
     * agent's {@code start.sh} to look for the stable name first - but the control plane's and the runner's
     * scripts kept their old globs ({@code next-control-plane-*-exec.jar}, {@code next-runner-*.jar}). A glob
     * that matches no file leaves the script at its "no packaged jar" branch, so those two deliveries could
     * not start at all: not a degraded install, an unstartable one. Every gate stayed green, because the
     * gates checked that the archive carried a jar and that the script was valid shell - never that the two
     * referred to the same file.
     *
     * <p>The claim here is therefore about the pair, not about either half: for each component, at least one
     * candidate the script offers must match the jar the assembly actually staged.
     */
    @Test
    void everyLaunchScriptOffersTheJarNameThePackageActuallyCarries() throws IOException {
        for (String component : COMPONENTS) {
            Path app = explodedRoot(component).resolve("app");
            List<String> staged =
                    children(app).stream().filter(name -> name.endsWith(".jar")).toList();
            assertFalse(
                    staged.isEmpty(),
                    "the " + component + " package stages no jar in app/, so there is nothing to start");

            String script =
                    Files.readString(explodedRoot(component).resolve("bin").resolve("start.sh"));
            List<String> candidates = new ArrayList<>();
            Matcher matcher = Pattern.compile("app/([A-Za-z0-9._*?-]+)").matcher(script);
            while (matcher.find()) {
                candidates.add(matcher.group(1));
            }
            assertFalse(
                    candidates.isEmpty(),
                    "the " + component + " start.sh names no jar candidate at all - it cannot start anything");

            boolean matched =
                    staged.stream().anyMatch(jar -> candidates.stream().anyMatch(pattern -> globMatches(pattern, jar)));
            assertTrue(
                    matched,
                    "the " + component + " start.sh looks for " + candidates + " but the package stages "
                            + staged + " - a glob that matches nothing means the delivery cannot start,"
                            + " and the name of the jar is the only thing that ties the two together");
        }
    }

    /** Shell glob semantics for the one wildcard the launch scripts use: a trailing {@code *} matches any tail. */
    private static boolean globMatches(String pattern, String name) {
        if (pattern.endsWith("*")) {
            return name.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        return pattern.equals(name);
    }

    /**
     * Both packages now carry a systemd template and a WinSW definition. The claims are split into
     * three tests because three different edits can break them, and a shared name would report all three
     * as one. Neither shape is exercised for real by this build - macOS has no systemd and is not Windows.
     */
    @Test
    void theSystemdUnitWritesThePidFileThePackagedScriptWrites() throws IOException {
        for (String component : COMPONENTS) {
            Path bin = explodedRoot(component).resolve("bin");
            String unit = Files.readString(bin.resolve("lightningpom-" + component + ".service"));
            assertTrue(
                    unit.contains("Type=forking"),
                    "the unit does not say how the packaged scripts"
                            + " behave, so Type=simple would make systemd watch a process that already exited");
            assertTrue(
                    unit.contains("PIDFile=${APP_HOME}/run/" + component + ".pid"),
                    "the unit's PIDFile does not match the file this package's start.sh writes");
            assertTrue(
                    unit.contains("${APP_HOME}") && unit.contains("${JAVA_HOME}"),
                    "the unit's placeholders were resolved at build time - a build machine's paths"
                            + " must not ship to a customer");
        }
    }

    @Test
    void theSystemdUnitRunsThePackagedScriptsRatherThanACopy() throws IOException {
        for (String component : COMPONENTS) {
            Path bin = explodedRoot(component).resolve("bin");
            String unit = Files.readString(bin.resolve("lightningpom-" + component + ".service"));
            assertTrue(
                    unit.contains("ExecStart=${APP_HOME}/bin/start.sh")
                            && unit.contains("ExecStop=${APP_HOME}/bin/stop.sh"),
                    "the unit stopped reusing this package's own scripts - the launch logic would now"
                            + " live in two places");
        }
    }

    /**
     * Follow-up: the agent refuses to start without a server and a name, and start.sh checks its
     * arguments rather than the environment. The unit has to supply both values and pass them through.
     */
    @Test
    void theAgentUnitSuppliesTheServerAndNameTheDaemonRequires() throws IOException {
        Path bin = explodedRoot("agent").resolve("bin");
        String unit = Files.readString(bin.resolve("lightningpom-agent.service"));
        assertTrue(
                unit.contains("Environment=\"LIGHTNINGPOM_SERVER=")
                        && unit.contains("Environment=\"LIGHTNINGPOM_AGENT_NAME="),
                "the agent unit does not set LIGHTNINGPOM_SERVER / LIGHTNINGPOM_AGENT_NAME - the agent"
                        + " refuses to start without both, and a template that never mentions them"
                        + " installs a service that restarts forever");
        assertTrue(
                unit.contains("--server=${LIGHTNINGPOM_SERVER}") && unit.contains("--name=${LIGHTNINGPOM_AGENT_NAME}"),
                "the agent unit sets the two values but does not pass --server/--name to start.sh -"
                        + " the wrapper checks its arguments, so the service would still exit 1");
    }

    @Test
    void theAgentArchiveCarriesTheRestartPathThatNeedsNoSetuid() throws IOException {
        Path bin = explodedRoot("agent").resolve("bin");
        Path rules = bin.resolve("50-lightningpom-agent.rules");
        Path dropIn = bin.resolve("no-new-privileges.conf");

        assertTrue(
                Files.isRegularFile(rules),
                "the agent archive carries no polkit rule, so a host that enables NoNewPrivileges has no way"
                        + " to restart the service and would break its own upgrade path");
        assertTrue(
                Files.isRegularFile(dropIn),
                "the agent archive carries no NoNewPrivileges drop-in, so the rule" + " has nothing to enable");

        String rule = Files.readString(rules);
        assertTrue(
                rule.contains("org.freedesktop.systemd1.manage-units")
                        && rule.contains("REPLACE_ME_WITH_THE_AGENT_USER"),
                "the rule does not grant manage-units to a placeholder user - an operator could not install it");
        assertTrue(
                Files.readString(dropIn).contains("NoNewPrivileges=yes"),
                "the drop-in does not set NoNewPrivileges, which is the whole point of shipping it");
    }

    @Test
    void theAgentArchiveDeclaresTheProtocolRangeItSpeaks() throws IOException {
        Path archive = matrixTarget().resolve(archiveName("agent") + ".tar.gz");
        PackageCompatibility compatibility = PackageCompatibility.read(Files.readAllBytes(archive))
                .orElseThrow(() -> new AssertionError("the agent archive carries no COMPATIBILITY declaration,"
                        + " so the platform would offer it to any peer without reading its protocol range"));

        assertTrue(
                compatibility.supports(ProtocolVersion.CURRENT),
                "the declared range " + compatibility.min() + ".." + compatibility.max()
                        + " does not include the protocol this platform speaks (" + ProtocolVersion.CURRENT + ")");
    }

    @Test
    void theWinswDefinitionNamesTheVersionThisBuildStamped() throws IOException {
        for (String component : COMPONENTS) {
            Path bin = explodedRoot(component).resolve("bin");
            String winsw = Files.readString(bin.resolve("lightningpom-" + component + ".xml"));
            String jar = moduleJar(component);
            assertTrue(
                    winsw.contains(jar),
                    "the WinSW definition does not name " + jar + " - the filtered version did not reach it: " + winsw);
            assertFalse(
                    winsw.contains("${project.version}"),
                    "the WinSW definition still carries the" + " unexpanded version placeholder");
            assertTrue(winsw.contains("<log mode=\"roll\"/>"), "the WinSW definition would grow an" + " unbounded log");
            assertTrue(
                    winsw.contains("<onfailure action=\"restart\""),
                    "the WinSW definition does not" + " restart a service that died, while the systemd one does");
        }
    }

    @Test
    void theRunnerUnitSuppliesTheServerAndNameTheDaemonRequires() throws IOException {
        Path bin = explodedRoot("runner").resolve("bin");
        String unit = Files.readString(bin.resolve("lightningpom-runner.service"));
        assertTrue(
                unit.contains("Environment=\"LIGHTNINGPOM_SERVER=")
                        && unit.contains("Environment=\"LIGHTNINGPOM_RUNNER_NAME="),
                "the runner unit does not set LIGHTNINGPOM_SERVER / LIGHTNINGPOM_RUNNER_NAME - the runner"
                        + " refuses to start without both, and a template that never mentions them"
                        + " installs a service that restarts forever");
        assertTrue(
                unit.contains("--server=${LIGHTNINGPOM_SERVER}") && unit.contains("--name=${LIGHTNINGPOM_RUNNER_NAME}"),
                "the unit passes its own environment through to start.sh, whose argument check is the"
                        + " one that runs");
    }

    @Test
    void theWinswDefinitionGivesTheRunnerItsTwoRequiredSettings() throws IOException {
        Path bin = explodedRoot("runner").resolve("bin");
        String winsw = Files.readString(bin.resolve("lightningpom-runner.xml"));
        assertTrue(
                winsw.contains("<env name=\"LIGHTNINGPOM_SERVER\"")
                        && winsw.contains("<env name=\"LIGHTNINGPOM_RUNNER_NAME\""),
                "the runner's WinSW definition does not set LIGHTNINGPOM_SERVER / LIGHTNINGPOM_RUNNER_NAME -"
                        + " java -jar <runner jar> exits at startup without them, and onfailure"
                        + " restarts it forever");
    }

    @Test
    void theWinswDefinitionGivesTheAgentItsTwoRequiredSettings() throws IOException {
        Path bin = explodedRoot("agent").resolve("bin");
        String winsw = Files.readString(bin.resolve("lightningpom-agent.xml"));
        assertTrue(
                winsw.contains("<env name=\"LIGHTNINGPOM_SERVER\"")
                        && winsw.contains("<env name=\"LIGHTNINGPOM_AGENT_NAME\""),
                "the WinSW definition does not set LIGHTNINGPOM_SERVER / LIGHTNINGPOM_AGENT_NAME -"
                        + " java -jar <agent jar> exits at startup without them, and onfailure"
                        + " restarts it forever");
    }

    /**
     * The definitions live in bin/, and WinSW resolves %BASE% to the directory holding its exe, so
     * every %BASE% path has to climb one level to reach the package root. A string that merely
     * contains the jar's name does not prove that the service can find it.
     */
    @Test
    void theWinswDefinitionsResolveTheirPathsFromTheBinDirectory() throws IOException {
        for (String component : COMPONENTS) {
            Path home = explodedRoot(component);
            Path bin = home.resolve("bin");
            String winsw = Files.readString(bin.resolve("lightningpom-" + component + ".xml"));

            String arguments = between(winsw, "<arguments>", "</arguments>");
            Matcher jar = Pattern.compile("-jar\\s+\"([^\"]+)\"").matcher(arguments);
            assertTrue(jar.find(), "the " + component + " WinSW definition names no -jar argument: " + arguments);
            Path jarPath = resolveFromBin(jar.group(1), bin);
            assertTrue(
                    Files.isRegularFile(jarPath),
                    "the " + component + " WinSW definition points at " + jarPath
                            + ", which the package does not contain - %BASE% is bin/, so the jar needs ..\\app");

            String working = between(winsw, "<workingdirectory>", "</workingdirectory>");
            Path workingPath = resolveFromBin(working, bin);
            assertEquals(
                    home.toAbsolutePath().normalize(),
                    workingPath.toAbsolutePath().normalize(),
                    "the " + component + " WinSW working directory is " + workingPath
                            + ", not the package root - the agent's default data directory would land in bin/");
        }
    }

    /**
     * Static validation of the two service definitions, the half a macOS or Windows build can honestly
     * check: the unit files parse as systemd unit syntax, the WinSW files are well-formed XML with the
     * elements WinSW requires, and the launch scripts pass a POSIX shell syntax check. None of this
     * claims a real service was started; that needs a Linux or Windows machine and stays recorded as
     * an external check.
     */
    @Test
    void theSystemdUnitsParseAsUnitFilesWithTheDirectivesTheScriptsNeed() throws IOException {
        for (String component : COMPONENTS) {
            Path unit = explodedRoot(component).resolve("bin").resolve("lightningpom-" + component + ".service");
            String text = Files.readString(unit);
            assertFalse(text.contains("\r"), "the " + component + " unit has CRLF line endings: " + unit);

            List<String> sections = new ArrayList<>();
            List<String> service = new ArrayList<>();
            String current = null;
            for (String raw : text.lines().toList()) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("[")) {
                    assertTrue(line.endsWith("]"), "unterminated section in " + unit + ": " + line);
                    current = line.substring(1, line.length() - 1).strip();
                    sections.add(current);
                    continue;
                }
                assertNotNull(current, "a directive appears before any section in " + unit + ": " + line);
                int equals = line.indexOf('=');
                assertTrue(equals > 0, "not a key=value directive in " + unit + ": " + line);
                String key = line.substring(0, equals).strip();
                assertTrue(
                        key.matches("[A-Za-z][A-Za-z0-9]*"),
                        "a directive name systemd would not accept in " + unit + ": " + key);
                if (current.equals("Service")) {
                    service.add(key + "=" + line.substring(equals + 1).strip());
                }
            }

            assertEquals(
                    List.of("Unit", "Service", "Install"),
                    sections,
                    "the " + component + " unit's sections are not the three systemd expects: " + sections);
            for (String required : List.of(
                    "Type=forking",
                    "PIDFile=${APP_HOME}/run/" + component + ".pid",
                    "Environment=\"JAVA_HOME=${JAVA_HOME}\"",
                    "WorkingDirectory=${APP_HOME}",
                    "ExecStart=${APP_HOME}/bin/start.sh",
                    "ExecStop=${APP_HOME}/bin/stop.sh",
                    "Restart=on-failure",
                    "RestartSec=10")) {
                assertTrue(
                        service.stream().anyMatch(entry -> entry.equals(required) || entry.startsWith(required + " ")),
                        "the " + component + " unit does not carry the directive start.sh/stop.sh need: " + required
                                + " in " + service);
            }
            assertTrue(
                    text.contains("Description=") && text.contains("WantedBy=multi-user.target"),
                    "the " + component + " unit lacks a description or an install target: " + unit);
        }
    }

    @Test
    void theWinswDefinitionsAreWellFormedXmlWithTheElementsWinswRequires() throws Exception {
        for (String component : COMPONENTS) {
            Path definition = explodedRoot(component).resolve("bin").resolve("lightningpom-" + component + ".xml");
            Element root = DocumentBuilderFactory.newInstance()
                    .newDocumentBuilder()
                    .parse(definition.toFile())
                    .getDocumentElement();
            assertEquals("configuration", root.getTagName(), "the WinSW root is not <configuration>: " + definition);
            assertEquals("lightningpom-" + component, textOf(root, "id"), "the WinSW service id is not stable");
            assertEquals("java", textOf(root, "executable"), "the WinSW service would not find its Java");
            assertTrue(
                    textOf(root, "arguments").contains("-jar \"%BASE%\\..\\app\\"),
                    "the WinSW arguments do not name the packaged jar: " + textOf(root, "arguments"));
            assertEquals(
                    "%BASE%\\..",
                    textOf(root, "workingdirectory"), "the WinSW working directory is not the package root");
            assertEquals("30 sec", textOf(root, "stoptimeout"), "the WinSW stop timeout was lost");

            List<Element> logs = children(root, "log");
            assertEquals(1, logs.size(), "the WinSW definition does not carry exactly one <log>: " + definition);
            assertEquals("roll", logs.getFirst().getAttribute("mode"), "the WinSW log would grow without bound");
            List<Element> onfailure = children(root, "onfailure");
            assertEquals(1, onfailure.size(), "the WinSW definition does not say what to do on failure");
            assertEquals("restart", onfailure.getFirst().getAttribute("action"), "the WinSW service would not restart");
            assertFalse(onfailure.getFirst().getAttribute("delay").isEmpty(), "the WinSW restart delay is missing");
        }
    }

    @Test
    void theLaunchScriptsPassAPosixShellSyntaxCheck() throws Exception {
        for (String component : COMPONENTS) {
            for (String script : List.of("start.sh", "stop.sh")) {
                Path file = explodedRoot(component).resolve("bin").resolve(script);
                Process process = new ProcessBuilder("sh", "-n", file.toString())
                        .redirectErrorStream(true)
                        .start();
                assertTrue(process.waitFor(20, TimeUnit.SECONDS), "sh -n did not finish for " + file);
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(
                        0,
                        process.exitValue(),
                        "bin/" + script + " in the " + component + " archive is not valid POSIX shell: " + output);
                assertEquals(
                        "#!/bin/sh",
                        Files.readAllLines(file).getFirst(),
                        "bin/" + script + " no longer starts with a POSIX shell shebang");
            }
        }
    }

    /**
     * The STABLE outer definitions - the ones an operator installs once and that survive every upgrade - must
     * follow the text `current` pointer the executor maintains. The release-local XML checked above points at
     * its own jar on purpose; these are a different file with a different job. POSIX gets that behaviour from
     * start.sh reading current, Windows from run-current.cmd; the control-plane WinSW unit therefore can no
     * longer bake current\app into its -jar argument (agent/runner keep the junction their UpgradeHelper writes).
     */
    @Test
    void theStableOuterDefinitionsFollowTheTextCurrentPointer() throws Exception {
        for (String component : SERVICES) {
            checkStableOuterDefinitions(component);
        }
    }

    private static void checkStableOuterDefinitions(String component) throws Exception {
        Path stable = archiveTop(component).resolve("bin");
        List<String> present = children(stable);
        assertTrue(present.contains("restart.sh"), "the stable bin/ has no restart.sh: " + present);
        assertTrue(present.contains("restart.cmd"), "the stable bin/ has no Windows restart.cmd: " + present);
        assertTrue(present.contains("run-current.cmd"), "the stable bin/ has no run-current.cmd: " + present);

        Path restart = stable.resolve("restart.sh");
        assertTrue(Files.isExecutable(restart), "restart.sh is not executable");
        assertEquals("#!/bin/sh", Files.readAllLines(restart).getFirst(), "restart.sh lost its POSIX shebang");
        assertEquals(0, shellCheck(restart), "restart.sh is not valid POSIX shell");
        String restartBody = Files.readString(restart, StandardCharsets.UTF_8);
        assertTrue(
                restartBody.contains("current") && restartBody.contains("stop.sh") && restartBody.contains("start.sh"),
                "restart.sh no longer stops the old release and starts the one current names");

        String restartCmd = Files.readString(stable.resolve("restart.cmd"), StandardCharsets.UTF_8);
        assertTrue(
                restartCmd.contains("current") && restartCmd.contains("start.bat") && restartCmd.contains("stop"),
                "restart.cmd no longer stops the old release and starts the one current names");

        Path wrapper = stable.resolve("run-current.cmd");
        String wrapperBody = Files.readString(wrapper, StandardCharsets.UTF_8);
        assertTrue(
                wrapperBody.contains("current")
                        && wrapperBody.contains("releases\\")
                        && wrapperBody.contains("java -jar"),
                "run-current.cmd no longer resolves the text pointer to that release's jar");

        Element outer = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(stable.resolve("lightningpom-" + component + ".xml").toFile())
                .getDocumentElement();
        assertEquals("cmd.exe", textOf(outer, "executable"), "the stable WinSW unit does not launch via cmd.exe");
        assertEquals(
                "/c \"%BASE%\\run-current.cmd\"",
                textOf(outer, "arguments"), "the stable WinSW unit does not call the text-pointer wrapper");
    }

    private static int shellCheck(Path file) throws Exception {
        Process process = new ProcessBuilder("sh", "-n", file.toString())
                .redirectErrorStream(true)
                .start();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS), "sh -n did not finish for " + file);
        return process.exitValue();
    }

    private static String textOf(Element parent, String tag) {
        List<Element> matches = children(parent, tag);
        assertFalse(matches.isEmpty(), "no <" + tag + "> under <" + parent.getTagName() + ">");
        return matches.getFirst().getTextContent().strip();
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> elements = new ArrayList<>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(tag)) {
                elements.add(element);
            }
        }
        return elements;
    }

    private static String between(String text, String start, String end) {
        int from = text.indexOf(start);
        int to = from < 0 ? -1 : text.indexOf(end, from + start.length());
        assertTrue(from >= 0 && to > from, "no " + start + " ... " + end + " in: " + text);
        return text.substring(from + start.length(), to);
    }

    private static Path resolveFromBin(String value, Path bin) {
        return Path.of(value.replace("%BASE%", bin.toString()).replace('\\', '/'))
                .normalize();
    }

    /**
     * Byte reproducibility is a delivery promise, so the instant is declared here. The root POM has no
     * parent (measured at its own baseline as well), and the Spring Boot BOM does not import properties, so
     * this value is not inherited from either. Measured with the property forced empty: packaged entries then
     * carry the build/source time instead of 1980-02-01T00:00:00Z, which is what makes this declaration -
     * rather than an archiver default - the thing the timestamp test depends on. With it in place, clean
     * builds in two directories produced identical archives (agent 109b5d6b..., control-plane 14f87588...).
     */
    @Test
    void theParentPomDeclaresTheBuildTimestampRatherThanInheritingIt() throws IOException {
        String pom = Files.readString(repositoryRoot().resolve("pom.xml"));
        assertTrue(
                pom.contains("<project.build.outputTimestamp>1980-02-01T00:00:00Z</project.build.outputTimestamp>"),
                "the parent pom no longer declares the build timestamp itself - inheriting it from the"
                        + " Spring Boot parent is a promise that parent can withdraw without this build"
                        + " noticing, and the archive bytes would move with nothing going red");
    }

    /**
     * The other half of the same promise: the declaration has to reach every entry. A file added later
     * that bypasses the archiver's normalization shows up here as one entry stamped with the build's own
     * clock.
     */
    @Test
    void everyPackagedEntryCarriesTheDeclaredBuildTimestamp() throws IOException {
        Instant declared = Instant.parse("1980-02-01T00:00:00Z");
        for (String component : COMPONENTS) {
            try (Stream<Path> walk = Files.walk(explodedRoot(component))) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    assertEquals(
                            declared,
                            Files.getLastModifiedTime(file).toInstant(),
                            file + " does not carry the declared build timestamp - the reproducibility"
                                    + " promise is only real when every entry is stamped from the property");
                }
            }
        }
    }

    /**
     * The delivered bytes, not the exploded directory the test above walks: every entry in the shipped
     * {@code tar.gz} has to carry the declared instant. Byte-for-byte equality across builds is still a
     * recorded measurement, but the timestamp is the entry field that moved when the declaration was
     * missing, and it is readable here without a registry or a second build.
     */
    @Test
    void everyTarEntryCarriesTheDeclaredBuildTimestamp() throws IOException {
        Instant declared = Instant.parse("1980-02-01T00:00:00Z");
        for (String component : COMPONENTS) {
            Path tarball = matrixTarget().resolve(archiveName(component) + ".tar.gz");
            try (InputStream raw = Files.newInputStream(tarball);
                    GZIPInputStream gzip = new GZIPInputStream(raw);
                    TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    assertEquals(
                            declared,
                            entry.getLastModifiedDate().toInstant(),
                            entry.getName() + " in " + tarball.getFileName()
                                    + " does not carry the declared build timestamp");
                }
            }
        }
    }

    /**
     * Reproducibility: the same descriptors run twice in this one build, the second time under
     * {@code -recheck}. If the two archives differ, the recipe depends on something outside its inputs -
     * the clock, an owner name, an optional gzip header field - and the next clean build on another machine
     * will ship different bytes for the same tree.
     *
     * <p>One thing this pair cannot see, written down rather than claimed: both runs enumerate the same
     * directories in one JVM seconds apart, so they share whatever order the filesystem hands them. An
     * archiver that ordered entries differently on another filesystem would pass here, and would pass the
     * cross-directory script too, which also runs on one machine. Nothing pins entry order today.
     */
    @Test
    void theSameTreeAssembledTwiceProducesTheSameBytes() throws IOException {
        for (String component : COMPONENTS) {
            Path first = matrixTarget().resolve(archiveName(component) + ".tar.gz");
            Path second = matrixTarget().resolve(archiveName(component) + "-recheck.tar.gz");
            assertTrue(
                    Files.isRegularFile(second),
                    "no " + second.getFileName() + " beside the first"
                            + " assembly - the recheck execution in next-dist/pom.xml is the witness this claim"
                            + " compares against, and deleting it would leave the byte promise unmeasured");
            long differing = Files.mismatch(first, second);
            assertEquals(
                    -1L,
                    differing,
                    "the two assemblies of the same tree differ at byte " + differing
                            + " (first sha256=" + sha256(first) + ", recheck sha256=" + sha256(second) + ") -"
                            + " something in the recipe now depends on the clock, the filesystem order or the build"
                            + " machine, so the same tree will not reproduce this archive elsewhere");
        }
    }

    /**
     * The first fields a byte comparison would catch, named individually so a failure says which one moved:
     * the gzip header must carry no build time, no optional file name/comment/extra field, and the
     * platform-neutral OS byte; every tar entry must be a regular file owned by uid/gid 0 with the fixed
     * owner name and a normal permission, and must not be a PAX or GNU long-name entry.
     */
    @Test
    void theCompressedStreamPinsTheFieldsThatDriftAcrossBuildMachines() throws IOException {
        for (String component : COMPONENTS) {
            Path tarball = matrixTarget().resolve(archiveName(component) + ".tar.gz");
            byte[] header = new byte[10];
            try (InputStream in = Files.newInputStream(tarball)) {
                assertEquals(
                        10,
                        in.readNBytes(header, 0, header.length),
                        tarball.getFileName() + " is shorter than a gzip header");
            }
            assertEquals(0x1f, header[0] & 0xff, tarball.getFileName() + " is not a gzip stream");
            assertEquals(0x8b, header[1] & 0xff, tarball.getFileName() + " is not a gzip stream");
            assertEquals(8, header[2] & 0xff, tarball.getFileName() + " does not use deflate");
            assertEquals(
                    0,
                    header[3] & 0xff,
                    "the gzip stream sets an optional field (name, comment, extra"
                            + " or header CRC), which makes the header length depend on the build host");
            assertEquals(
                    0,
                    ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt(),
                    "the gzip header carries a modification time - the archive is dated by whoever built it");
            assertEquals(
                    255,
                    header[9] & 0xff,
                    "the gzip OS byte names a build platform; a fixed 255 is what"
                            + " lets an archive built on one OS match one built on another");

            try (InputStream raw = Files.newInputStream(tarball);
                    GZIPInputStream gzip = new GZIPInputStream(raw);
                    TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    assertTrue(
                            entry.isFile(),
                            entry.getName() + " is not a regular file - directory or link"
                                    + " entries carry metadata the file sets do not declare");
                    assertFalse(
                            entry.isPaxHeader(),
                            entry.getName() + " is a PAX header, whose key order and"
                                    + " encoding are another build-machine dependency");
                    assertFalse(entry.isGNULongNameEntry(), entry.getName() + " is a GNU long-name entry");
                    assertEquals(0L, entry.getLongUserId(), entry.getName() + " records a build-machine uid");
                    assertEquals(0L, entry.getLongGroupId(), entry.getName() + " records a build-machine gid");
                    assertEquals("root", entry.getUserName(), entry.getName() + " records the build user");
                    assertEquals("root", entry.getGroupName(), entry.getName() + " records the build group");
                    int permissions = entry.getMode() & 0777;
                    assertTrue(
                            permissions == 0644 || permissions == 0755,
                            entry.getName() + " carries mode " + Integer.toOctalString(permissions)
                                    + " - the package has two modes by design");
                }
            }
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    @Test
    void oneVersionIsWrittenIntoEveryArchive() throws IOException {
        String firstVersion = versionOf("access-gateway");
        byte[] first = null;
        for (String component : COMPONENTS) {
            assertEquals(
                    firstVersion,
                    versionOf(component),
                    "the " + component + " archive was stamped with a different version - the whole point"
                            + " of the single property in next-dist/pom.xml is that no component ships at"
                            + " a version its siblings do not");
            byte[] versionFile = Files.readAllBytes(explodedRoot(component).resolve("VERSION"));
            if (first == null) {
                first = versionFile;
            } else {
                assertArrayEquals(
                        first,
                        versionFile,
                        "the " + component + " VERSION file differs from the control plane's although both"
                                + " archives were built from this module - a per-component VERSION would be a"
                                + " second owner of a fact that has exactly one");
            }
        }
        String text = new String(first, StandardCharsets.UTF_8);
        assertTrue(
                text.contains(firstVersion),
                "VERSION does not carry the version its own directory name carries (" + firstVersion
                        + ") - filtering silently left the placeholder in place");
    }

    /**
     * The version an archive was stamped with, taken from the directory assembly wrote rather than
     * from a literal: a test that hard-codes 0.0.1-SNAPSHOT would go red on the next version bump and
     * say nothing about the delivery.
     */
    private static String versionOf(String component) throws IOException {
        String name = archiveName(component);
        String prefix = "lightningpom-" + component + "-";
        assertTrue(name.startsWith(prefix), "unexpected archive name " + name);
        return name.substring(prefix.length());
    }

    private static String archiveName(String component) throws IOException {
        List<String> candidates = children(matrixTarget()).stream()
                .filter(name -> name.startsWith("lightningpom-" + component + "-") && name.endsWith(".tar.gz"))
                // The recheck assembly is the witness the byte comparison reads; it is not the deliverable
                // name, so every claim about "the archive" keeps pointing at the first one.
                .filter(name -> !name.endsWith("-recheck.tar.gz"))
                .toList();
        assertEquals(
                1,
                candidates.size(),
                "expected exactly one " + component + " archive in " + matrixTarget() + ", found " + candidates);
        return candidates.getFirst().substring(0, candidates.getFirst().length() - ".tar.gz".length());
    }

    private static Path archiveTop(String component) throws IOException {
        Path outer = matrixTarget().resolve(archiveName(component));
        return outer.resolve(archiveName(component));
    }

    private static Path explodedRoot(String component) throws IOException {
        Path outer = matrixTarget().resolve(archiveName(component));
        Path inner = outer.resolve(archiveName(component));
        assertTrue(
                Files.isDirectory(inner),
                "assembly wrote the exploded " + component + " layout to an" + " unexpected place - expected " + inner);
        Path releases = inner.resolve("releases");
        if (Files.isDirectory(releases)) {
            try (Stream<Path> versions = Files.list(releases)) {
                List<Path> dirs = versions.filter(Files::isDirectory).toList();
                assertTrue(
                        dirs.size() == 1, "each archive must hold exactly one release under releases/, found " + dirs);
                return dirs.getFirst();
            }
        }
        return inner;
    }

    private static List<String> children(Path directory) throws IOException {
        try (Stream<Path> walk = Files.list(directory)) {
            List<String> names = new ArrayList<>();
            walk.forEach(path -> names.add(path.getFileName().toString()));
            names.sort(String::compareTo);
            return names;
        }
    }

    /**
     * Where the matrix module puts its build output, resolved from the reactor root rather than from
     * this module's own directory: these claims are about an artifact another module produced.
     */
    static Path matrixTarget() {
        return repositoryRoot().resolve("next-dist").resolve("target");
    }

    private static Path repositoryRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-archtests")) ? here : here.getParent();
        assertTrue(
                root != null && Files.isRegularFile(root.resolve("next-dist/pom.xml")),
                "cannot find next-dist/pom.xml from " + here + " - the delivery claims have nothing"
                        + " to read without the matrix module in the same reactor");
        return root;
    }
}
