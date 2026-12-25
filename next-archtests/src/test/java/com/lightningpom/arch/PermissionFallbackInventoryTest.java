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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Freezes the legacy permission fallback: every named entry must be a registered accepted risk, every
 * registration must name a live entry, and every test that opts out of the default binding must be in
 * the ratchet ledger. The point is that the residual \"no context means whole-tenant\" path can only
 * shrink by a visible edit - an unregistered entry or an unlisted opt-out fails here.
 */
class PermissionFallbackInventoryTest {

    private static final Pattern LEGACY_ENTRY = Pattern.compile("(?:legacyEntry|legacyTask)\\(\\s*\"([^\"]+)\"");
    private static final String RISKS = "docs/security/accepted-risks.md";
    private static final String RATCHET = "permission-strict-optouts.tsv";
    private static final String RATCHET_DIR = "next-archtests";

    @Test
    void everyLegacyEntryIsARegisteredAcceptedRiskAndEveryRegistrationIsLive() throws IOException {
        Set<String> registered = registeredNames();
        assertTrue(
                registered.size() >= 15,
                "only " + registered.size() + " permits are registered in " + RISKS
                        + " - the parse or the ledger has broken");

        List<String> unregistered = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Path source : productionSources()) {
            Matcher matcher = LEGACY_ENTRY.matcher(Files.readString(source, StandardCharsets.UTF_8));
            while (matcher.find()) {
                seen.add(matcher.group(1));
                if (!registered.contains(matcher.group(1))) {
                    unregistered.add(source + " -> " + matcher.group(1));
                }
            }
        }
        assertFalse(
                seen.isEmpty(), "no legacyEntry literal was found in main sources - the scan is wrong, not the tree");
        assertTrue(
                unregistered.isEmpty(),
                "these background entries use the legacy fallback without a registered accepted risk:\n"
                        + String.join("\n", unregistered)
                        + "\n - register them in "
                        + RISKS
                        + " with owner and review date, or bind a real snapshot instead");

        List<String> stale = new ArrayList<>();
        for (String name : registered) {
            if (!seen.contains(name)) {
                stale.add(name);
            }
        }
        assertTrue(
                stale.isEmpty(),
                "these registered permits no longer appear in the code (retire them in the same change): " + stale);
    }

    @Test
    void everyStrictOptOutIsInTheRatchetLedger() throws IOException {
        Path ratchet = resolveLedger();
        Set<String> listed = new LinkedHashSet<>();
        for (String line : Files.readAllLines(ratchet, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            listed.add(trimmed.split("\\t")[0]);
        }
        assertFalse(listed.isEmpty(), "the ratchet ledger " + RATCHET + " lists nothing - it has broken");

        List<String> unlisted = new ArrayList<>();
        for (Path root : testRoots()) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file :
                        files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    if (!source.contains("@StrictPermissionContext")) {
                        continue;
                    }
                    String className = file.getFileName().toString().replace(".java", "");
                    for (String method : annotatedMethods(source)) {
                        String key = root.getFileName() + ":" + className + "#" + method;
                        String fqcn = guessPackage(source) + "." + className + "#" + method;
                        if (!listed.contains(fqcn)) {
                            unlisted.add(key + " (expected ledger key " + fqcn + ")");
                        }
                    }
                }
            }
        }
        assertTrue(
                unlisted.isEmpty(),
                "these tests opt out of the default legacy binding without being ratcheted:\n"
                        + String.join("\n", unlisted)
                        + "\n - add them to "
                        + RATCHET
                        + " with a reason in the same change");
    }

    /** The fail-closed contract itself: the authorizer must distinguish missing from invalid. */
    @Test
    void theAuthorizerFreezesTheThreeStateContract() throws IOException {
        Path authorizer =
                repoRoot().resolve("next-common/src/main/java/com/lightningpom/core/security/RoleBasedAuthorizer.java");
        String source = Files.readString(authorizer, StandardCharsets.UTF_8);
        assertTrue(source.contains("ContextState.BOUND"), "BOUND handling is gone");
        assertTrue(source.contains("ContextState.LEGACY_PERMITTED"), "the named permit path is gone");
        assertTrue(
                source.contains("ContextState.INVALID"),
                "the INVALID state is no longer distinguished - a parse failure would read as absent");
    }

    /** The ledger lives beside this test; a full-gate run and a module-only run sit at different cwds. */
    private static Path resolveLedger() {
        Path direct = Path.of("").toAbsolutePath().resolve(RATCHET);
        if (Files.exists(direct)) {
            return direct;
        }
        Path underModule = Path.of("").toAbsolutePath().resolve(RATCHET_DIR).resolve(RATCHET);
        if (Files.exists(underModule)) {
            return underModule;
        }
        return repoRoot().resolve(RATCHET_DIR).resolve(RATCHET);
    }

    private static Set<String> registeredNames() throws IOException {
        Set<String> names = new LinkedHashSet<>();
        for (String line : Files.readAllLines(repoRoot().resolve(RISKS), StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("|") && !trimmed.startsWith("|---") && !trimmed.contains("许可名")) {
                String name = trimmed.split("\\|")[1].trim();
                if (!name.isBlank()) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private static List<Path> productionSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> roots = Files.list(repoRoot())) {
            for (Path root : roots.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path main = root.resolve("src/main");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(main)) {
                    files.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
                }
            }
        }
        return sources;
    }

    private static List<Path> testRoots() throws IOException {
        List<Path> roots = new ArrayList<>();
        try (Stream<Path> top = Files.list(repoRoot())) {
            for (Path module : top.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path tests = module.resolve("src/test/java");
                if (Files.isDirectory(tests)) {
                    roots.add(tests);
                }
            }
        }
        return roots;
    }

    /** Method names that carry the annotation: one per line pair in the file. */
    private static List<String> annotatedMethods(String source) {
        List<String> methods = new ArrayList<>();
        Matcher matcher = Pattern.compile(
                        "@StrictPermissionContext(?:\\s*\\([^)]*\\))?\\s*(?:@\\w+(?:\\([^)]*\\))?\\s*)*(\\w+)\\s*\\(")
                .matcher(source);
        while (matcher.find()) {
            methods.add(matcher.group(1));
        }
        return methods;
    }

    private static String guessPackage(String source) {
        Matcher matcher =
                Pattern.compile("^package\\s+([\\w.]+);", Pattern.MULTILINE).matcher(source);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("next-archtests") ? here.getParent() : here;
    }
}
