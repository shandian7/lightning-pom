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
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Ratchet for duplicate production class names across modules.
 *
 * <p>The 2026-12-23 convergence pass removed sixteen word-for-word copies: nine shared controller/crypto/port
 * helpers went into the platform starter or the shared kernel, and six cross-service HTTP client adapters went
 * into {@code next-service-clients}. What remains are thirty pairs that are deliberate: either a
 * package-private helper beside a shared kernel use case (invisible across packages), a service-local port or
 * view backed by different storage, or two genuinely different contracts that happen to share a name.
 *
 * <p>Every remaining duplicate is argued in {@link #ALLOWED}. A new duplicate class name fails the build;
 * an entry that stops being a duplicate also fails so the list can only shrink. This keeps the 2026-12-23
 * convergence from quietly rotting back into copied implementations.
 */
class DuplicateClassNameTest {

    private static final Map<String, String> ALLOWED = Map.ofEntries(
            // Package-private shared-kernel helpers: callers in each package can only see their own copy.
            Map.entry("AgentScope", "package-private agent dispatch scope beside common and service use cases"),
            Map.entry("AuditChainWalker", "different chain contracts: AuditChain/AuditRecorder vs AuditChainQuery"),
            Map.entry("DockerReadScope", "package-private scope used by 14 common docker use cases and asset copy"),
            Map.entry("FleetSweep", "package-private fleet sweep beside ListFleetAgentsUseCase"),
            Map.entry("TransferRecorder", "package-private transfer audit recorder beside common and asset use cases"),
            // Different wire contracts that happen to share a name.
            Map.entry("CommandOutput", "wire CommandOutput record in common vs runner-local (exit, text) result"),
            Map.entry(
                    "CommandRefusedException",
                    "agent-local refusal exception vs common port refusal with different constructor and message"),
            Map.entry(
                    "PipelineCrossTenantAccess",
                    "identity-side client-backed authorization vs pipeline-side local-store authorization"),
            // Service-local ports, views and client adapters that bind different storage or peer contracts.
            Map.entry("AgentSessionHandler", "gateway session handler vs client-side session handler per service"),
            Map.entry("AgentSessionLifecycle", "gateway server-side session lifecycle vs agent-side lifecycle"),
            Map.entry("BuildConfig", "observability client view vs pipeline-build domain record"),
            Map.entry("BuildConfigStore", "observability client port vs pipeline-build store port"),
            Map.entry("BuildReleaseStore", "observability client port vs pipeline-build store port"),
            Map.entry("CommandRun", "asset domain record vs pipeline client view"),
            Map.entry("CommandRunStore", "asset domain store vs pipeline client store"),
            Map.entry("CommandRunView", "asset controller view vs identity client view"),
            Map.entry("MetricsConfiguration", "observability metrics config vs starter metrics config"),
            Map.entry("PipelineDefinitionSummary", "identity client summary vs pipeline domain summary"),
            Map.entry("PullFileUseCase", "asset file use case vs pipeline client-side adapter"),
            Map.entry("RemotePipelineClient", "aigc and identity client adapters for different pipeline surfaces"),
            Map.entry("RemoteSessionRegistry", "gateway and asset session registries with different client surfaces"),
            Map.entry("RunScriptUseCase", "asset script use case vs pipeline client-side adapter"),
            Map.entry("Script", "asset domain record vs pipeline client view"),
            Map.entry("ScriptApi", "asset and identity script route views bound to different backing records"),
            Map.entry("ScriptStore", "asset domain store vs pipeline client store"),
            Map.entry("SystemSettingsService", "observability client service vs system-config application service"),
            Map.entry("TransferSpool", "gateway, asset and pipeline transfer spools with distinct storage roles"),
            Map.entry("UpgradeJobService", "asset client service vs system-config application service"),
            Map.entry("UpgradePackage", "asset client view vs system-config domain record"),
            Map.entry("UserDirectory", "asset client port vs identity domain port"));

    @Test
    void noUnexpectedDuplicateProductionClassNames() throws IOException {
        Path root = RepoTree.root();
        Map<String, List<String>> filesByName = new LinkedHashMap<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.sorted().toList()) {
                if (!module.getFileName().toString().startsWith("next-")) {
                    continue;
                }
                Path sources = module.resolve("src/main/java");
                if (!Files.isDirectory(sources)) {
                    continue;
                }
                try (Stream<Path> stream = Files.walk(sources)) {
                    for (Path file : stream.filter(p -> p.toString().endsWith(".java"))
                            .sorted()
                            .toList()) {
                        String name = file.getFileName().toString().replace(".java", "");
                        filesByName
                                .computeIfAbsent(name, ignored -> new ArrayList<>())
                                .add(root.relativize(file).toString().replace('\\', '/'));
                    }
                }
            }
        }

        TreeSet<String> duplicates = new TreeSet<>();
        for (Map.Entry<String, List<String>> entry : filesByName.entrySet()) {
            if (entry.getValue().size() >= 2) {
                duplicates.add(entry.getKey());
            }
        }
        List<String> unregistered = new ArrayList<>();
        for (String name : duplicates) {
            if (!ALLOWED.containsKey(name)) {
                unregistered.add(name + " -> " + filesByName.get(name));
            }
        }
        assertTrue(
                unregistered.isEmpty(),
                "new duplicate production class names must be converged onto one implementation or given a"
                        + " written argument in DuplicateClassNameTest:\n  "
                        + String.join("\n  ", unregistered));

        List<String> stale = new ArrayList<>();
        for (String name : ALLOWED.keySet()) {
            if (!duplicates.contains(name)) {
                stale.add(name + ": no longer duplicated, remove the exemption (" + ALLOWED.get(name) + ")");
            }
        }
        assertTrue(
                stale.isEmpty(),
                "exemption list is a ratchet and can only shrink; clean up these entries:\n  "
                        + String.join("\n  ", stale));
    }
}
