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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * Permanent boundary gate for the shared kernel ({@code next-common}).
 *
 * <p>The split's kernel rule is deliberately two-layered: {@code next-common} holds wire contracts, shared value
 * types and the stateless domain services / use-case orchestration that two or more services must agree on;
 * real file, socket and process I/O lives in {@code next-runtime-io} or in the owning service. This test turns
 * that rule into two automatic checks so it never depends on a one-off grep again:
 *
 * <ol>
 *   <li>No production source in {@code next-common} calls a file, channel, network or process-launch entry
 *       point. {@code ProcessTermination}'s {@code ProcessHandle} observation is a bounded cleanup helper, not a
 *       launch or data I/O, and stays allowed.</li>
 *   <li>Every top-level {@code class} in {@code next-common} must be referenced by at least two production
 *       modules, or appear in {@link #EXEMPTIONS} with an explicit reason. Exemptions are a ratchet: an entry
 *       that is no longer in the kernel, or has become genuinely shared, fails the test so the list can only
 *       shrink.</li>
 * </ol>
 *
 * <p>The thirteen shared-use-case details in the exemption list were measured in the 2026-12-23 boundary pass:
 * each is referenced by only one service, but its caller in {@code next-common} is used by several services
 * (for example {@code TenantStore} by ten, {@code AssetStore} by five, {@code RolePolicy} by four). Moving the
 * detail out would force the shared caller into a service or duplicate it across services. The eight
 * kernel-internal helpers have no external production caller and exist only inside the shared layer.
 */
class SharedKernelBoundaryTest {

    /** File, channel, network and process-launch entry points forbidden in the shared kernel. */
    private static final Pattern IO_ENTRY = Pattern.compile(
            "java\\.nio\\.file\\.(Files|FileSystems|Paths|StandardOpenOption|StandardCopyOption|LinkOption"
                    + "|AtomicMoveNotSupportedException)"
                    + "|java\\.nio\\.channels"
                    + "|java\\.net\\.(Socket|ServerSocket|DatagramSocket|HttpURLConnection|URLConnection)"
                    + "|java\\.net\\.http"
                    + "|java\\.lang\\.ProcessBuilder"
                    + "|Runtime\\.getRuntime\\(\\)\\.exec");

    private static final Pattern TOP_LEVEL_CLASS = Pattern.compile(
            "^(?:public\\s+)?(?:final\\s+|abstract\\s+)?class\\s+([A-Za-z0-9_]+)\\b", Pattern.MULTILINE);

    /**
     * Classes whose single-module (or zero-module) reference count is structurally justified, with the shared
     * caller or kernel-internal role that keeps them here. Keys are simple class names in {@code next-common}.
     */
    private static final Map<String, String> EXEMPTIONS = Map.ofEntries(
            Map.entry(
                    "AgentPublicKeys",
                    "used by RegisterAgentUseCase / RegisterRunnerUseCase, shared by gateway and pipeline"),
            Map.entry("AuditChainWalker", "used by ReadAuditChainUseCase, shared by aigc and audit-service"),
            Map.entry(
                    "BuildContract",
                    "used by BuildJob / BuildArtifacts / BuildOutcome, shared by agent, runner and pipeline"),
            Map.entry(
                    "DockerReadScope",
                    "used by 14 common docker use cases, shared by gateway, aigc and asset-operations"),
            Map.entry("FleetSweep", "used by ListFleetAgentsUseCase, shared by asset-operations and system-config"),
            Map.entry("PageSlices", "used by AccountInvitationStore / AssetStore, shared across five service modules"),
            Map.entry(
                    "PipelineChainsDisabledException",
                    "thrown by PipelineFeatures, shared by identity-access and pipeline-build"),
            Map.entry(
                    "PipelineDagDisabledException",
                    "thrown by PipelineFeatures, shared by identity-access and pipeline-build"),
            Map.entry(
                    "PipelineFormatUnsupportedException",
                    "thrown by PipelineFeatures, shared by identity-access and pipeline-build"),
            Map.entry("RoleEscalationException", "thrown by RolePolicy, shared by aigc, identity-access and starter"),
            Map.entry("ScriptTemplateException", "thrown by ScriptTemplate, shared by asset-operations and pipeline"),
            Map.entry("TenantStatusUnavailableException", "thrown by TenantStore, shared by ten service modules"),
            Map.entry("UnknownFrameTypeException", "thrown by FrameCodec, shared by gateway and agent"),
            Map.entry("ActionCatalog", "kernel-internal action catalog checked by ActionCatalogInventoryTest"),
            Map.entry("BuildOpenValidation", "kernel-internal validation helper for build contracts"),
            Map.entry("CommandRejectedException", "kernel-internal command exception type"),
            Map.entry("EnvironmentPolicy", "kernel-internal environment policy helper"),
            Map.entry("FleetTally", "kernel-internal agent and transfer count helper for ReadOpsSummaryUseCase"),
            Map.entry("GitUrls", "kernel-internal git URL helper"),
            Map.entry("SvnJobChecks", "kernel-internal SVN job validation helper"),
            Map.entry("WireText", "kernel-internal wire text helper"));

    @Test
    void sharedKernelHasNoIoImplementations() throws IOException {
        Path root = RepoTree.root();
        List<String> hits = new ArrayList<>();
        for (Path source : javaSources(root.resolve("next-common/src/main"))) {
            Matcher matcher = IO_ENTRY.matcher(Files.readString(source));
            while (matcher.find()) {
                hits.add(root.relativize(source) + " -> " + matcher.group());
            }
        }
        assertTrue(
                hits.isEmpty(),
                "next-common must stay free of file/channel/network/process-launch I/O; real I/O belongs in"
                        + " next-runtime-io or the owning service. Offending entry points:\n  "
                        + String.join("\n  ", hits));
    }

    @Test
    void sharedKernelClassesAreSharedOrExplicitlyExempt() throws IOException {
        Path root = RepoTree.root();
        Path kernel = root.resolve("next-common/src/main");
        List<Path> kernelSources = javaSources(kernel);
        List<Path> consumerSources = new ArrayList<>();
        List<String> consumerModules = new ArrayList<>();
        for (Path module : moduleDirs(root)) {
            if (module.getFileName().toString().equals("next-common")) {
                continue;
            }
            List<Path> sources = javaSources(module.resolve("src/main"));
            if (!sources.isEmpty()) {
                consumerModules.add(module.getFileName().toString());
                consumerSources.addAll(sources);
            }
        }
        List<String> consumerText = new ArrayList<>();
        for (Path source : consumerSources) {
            consumerText.add(Files.readString(source));
        }

        Map<String, Set<String>> consumersByFile = new LinkedHashMap<>();
        for (Path source : kernelSources) {
            String text = Files.readString(source);
            Matcher matcher = TOP_LEVEL_CLASS.matcher(text);
            if (!matcher.find()) {
                continue;
            }
            String simpleName = matcher.group(1);
            if (!source.getFileName().toString().equals(simpleName + ".java")) {
                continue;
            }
            Set<String> modules = new TreeSet<>();
            Pattern reference = Pattern.compile("\\b" + simpleName + "\\b");
            for (int i = 0; i < consumerSources.size(); i++) {
                if (reference.matcher(consumerText.get(i)).find()) {
                    modules.add(moduleOf(root, consumerSources.get(i), consumerModules));
                }
            }
            consumersByFile.put(root.relativize(source).toString(), modules);
        }

        List<String> unregistered = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : consumersByFile.entrySet()) {
            String simpleName = Path.of(entry.getKey()).getFileName().toString().replace(".java", "");
            if (entry.getValue().size() < 2 && !EXEMPTIONS.containsKey(simpleName)) {
                unregistered.add(entry.getKey() + " (referenced by " + entry.getValue() + ")");
            }
        }
        assertTrue(
                unregistered.isEmpty(),
                "single-module or unused classes must be sunk into their owning service or given a written"
                        + " exemption in SharedKernelBoundaryTest:\n  "
                        + String.join("\n  ", unregistered));

        List<String> stale = new ArrayList<>();
        for (Map.Entry<String, String> exemption : EXEMPTIONS.entrySet()) {
            String path = null;
            for (String recorded : consumersByFile.keySet()) {
                if (recorded.endsWith("/" + exemption.getKey() + ".java")) {
                    path = recorded;
                    break;
                }
            }
            if (path == null) {
                stale.add(exemption.getKey() + ": no longer in next-common (" + exemption.getValue() + ")");
            } else if (consumersByFile.get(path).size() >= 2) {
                stale.add(exemption.getKey() + ": now shared by " + consumersByFile.get(path)
                        + ", remove the exemption (" + exemption.getValue() + ")");
            }
        }
        assertTrue(
                stale.isEmpty(),
                "exemption list is a ratchet and can only shrink; clean up these entries:\n  "
                        + String.join("\n  ", stale));
    }

    private static List<Path> javaSources(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
    }

    private static List<Path> moduleDirs(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> stream = Files.list(root)) {
            for (Path module : stream.sorted().toList()) {
                if (module.getFileName().toString().startsWith("next-") && Files.isDirectory(module)) {
                    out.add(module);
                }
            }
        }
        return out;
    }

    private static String moduleOf(Path root, Path source, List<String> modules) {
        String relative = root.relativize(source).toString().replace('\\', '/');
        for (String module : modules) {
            if (relative.startsWith(module + "/")) {
                return module;
            }
        }
        return "unknown";
    }
}
