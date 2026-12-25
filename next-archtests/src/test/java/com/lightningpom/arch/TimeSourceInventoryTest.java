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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The time source is injected, not called: {@link java.time.Clock} is a bean (TimeConfiguration) and main
 * code takes it through the constructor, because a controller that answers "when" from {@code Instant.now()}
 * cannot be asked "what did you record at that moment" in a test.
 *
 * <p>The control plane was delivered whole - its main sources carry zero direct calls, and the gate holds
 * that line strictly. The other modules keep a ratchet: today's count is their ceiling, every ceiling may
 * only shrink, and reaching zero is how a module leaves the table. The survey that sized these ceilings
 * counted 271 direct calls in main sources on 2026-11-22 (the risk report's 686 includes test sources,
 * which are deliberately out of scope here - tests may freeze their own time however they like).
 *
 * <p>The floors exist for the scanner, not the code: if the walk stops finding calls it once found, the
 * instrument has broken, and the message says so rather than congratulating a silent tree.
 */
class TimeSourceInventoryTest {

    /** Per-module ceilings for main sources, resized 2026-12-20 after the service split. */
    private static final Map<String, Integer> CEILINGS = Map.ofEntries(
            Map.entry("next-common", 1),
            // The two calls the shared TCK concurrency harnesses make are inherent to what they are:
            // they drive real threads against a real clock, and the tree they moved into is this one.
            Map.entry("next-platform-starter", 2),
            Map.entry("next-access-gateway", 18),
            Map.entry("next-identity-access", 15),
            Map.entry("next-asset-operations", 21),
            Map.entry("next-pipeline-build", 3),
            Map.entry("next-aigc", 0),
            Map.entry("next-observability", 0),
            Map.entry("next-system-config", 0),
            Map.entry("next-audit-service", 0),
            Map.entry("next-agent", 8),
            Map.entry("next-runner", 15));

    /** Modules swept whole; a single direct call here is a regression. */
    private static final java.util.List<String> SWEPT_MODULES =
            java.util.List.of("next-aigc", "next-observability", "next-system-config", "next-audit-service");

    /** Scanner sanity: the modules above carried 82 calls after the split survey. */
    private static final int TOTAL_FLOOR = 75;

    @Test
    void mainCodeTakesItsTimeFromTheClockNotFromInstantNow() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (String module : CEILINGS.keySet().stream().sorted().toList()) {
            int counted = countCalls(repoRoot().resolve(module).resolve("src/main"));
            counts.put(module, counted);
            total += counted;
        }

        assertTrue(
                total >= TOTAL_FLOOR,
                "only " + total + " direct Instant.now() calls were found across main sources, below the" + " floor of "
                        + TOTAL_FLOOR + " - the walk or the counting has broken, not the code");

        for (Map.Entry<String, Integer> ceiling : CEILINGS.entrySet()) {
            int counted = counts.get(ceiling.getKey());
            assertTrue(
                    counted <= ceiling.getValue(),
                    counted + " direct Instant.now() calls in " + ceiling.getKey()
                            + "/src/main, above the ceiling of " + ceiling.getValue()
                            + " - take the time through a Clock parameter or a constructor-injected Clock bean"
                            + " instead, or lower the ceiling here with the ledger citation for the shrink");
        }

        for (String sweptModule : SWEPT_MODULES) {
            int swept = counts.get(sweptModule);
            assertTrue(
                    swept == 0,
                    swept + " direct Instant.now() calls remain in " + sweptModule
                            + "/src/main - this module keeps its time from an injected Clock bean;"
                            + " take the time through the clock instead");
        }

        System.out.println("[clock] total=" + total + " " + counts);
    }

    private static int countCalls(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int count = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList()) {
                String source = stripComments(Files.readString(file));
                int index = 0;
                while ((index = source.indexOf("Instant.now()", index)) >= 0) {
                    count++;
                    index += "Instant.now()".length();
                }
            }
        }
        return count;
    }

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

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        throw new IllegalStateException("no repository root above " + here);
    }
}
