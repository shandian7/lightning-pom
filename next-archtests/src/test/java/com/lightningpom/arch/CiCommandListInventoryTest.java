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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The two CI files are copies on purpose - Gitee Go is the pipeline that runs, GitHub Actions is the
 * readable twin - and before this class nothing compared their command lists. The headers had already
 * drifted (one said "first run", the handoff recorded two red runs), which is the first symptom of a
 * hand-synchronised copy.
 *
 * <p>This compares the gate commands, not the YAML: the two surfaces spell the frontend job differently
 * (one command per step against one shell line), so the reader splits {@code &&} and drops the setup
 * commands. A floor keeps "both lists are empty" from reading as agreement.
 */
class CiCommandListInventoryTest {

    private static final Pattern GITHUB_RUN = Pattern.compile("^\\s*-\\s+run:\\s*(.+)$");
    private static final Pattern GITEE_COMMAND = Pattern.compile(
            "^\\s*-\\s+((?:\\./)?mvnw?\\s+.+|pnpm\\s+.+|cd\\s+ui.*|bash\\s+tools/[a-z-]+\\.sh|node\\s+tools/[a-z-]+\\.mjs)$");
    /** The version-bump gate is a shell command, not a build command, so the two readers name it apart. */
    private static final Pattern GITHUB_VERSION_GATE =
            Pattern.compile("^\\s*-\\s+run:\\s*(bash tools/version-bump-gate\\.sh)$");

    private static final Pattern GITEE_VERSION_GATE = Pattern.compile("^\\s*-\\s*(bash tools/version-bump-gate\\.sh)$");
    private static final String VERSION_GATE = "bash tools/version-bump-gate.sh";

    /** Same reason as the version gate: a shell command whose spelling differs between the two surfaces. */
    private static final Pattern GITHUB_PUSH_EVIDENCE =
            Pattern.compile("^\\s*-\\s+run:\\s*(bash tools/push-evidence\\.sh)$");

    private static final Pattern GITEE_PUSH_EVIDENCE = Pattern.compile("^\\s*-\\s*(bash tools/push-evidence\\.sh)$");
    private static final String PUSH_EVIDENCE = "bash tools/push-evidence.sh";

    @Test
    void theTwoPipelinesRunTheSameGateCommands() throws IOException {
        Set<String> github = gateCommands(read(".github/workflows/build.yml"), GITHUB_RUN, false);
        Set<String> gitee = gateCommands(read(".workflow/build.yml"), GITEE_COMMAND, true);
        // The version gate is spelled differently on the two surfaces (`run:` against a bare command),
        // so it is normalised out of the build-command comparison and asserted on its own.
        github.removeIf(command -> command.equals(VERSION_GATE) || command.equals(PUSH_EVIDENCE));
        gitee.removeIf(command -> command.equals(VERSION_GATE) || command.equals(PUSH_EVIDENCE));
        assertEquals(
                Set.of(PUSH_EVIDENCE),
                gateCommands(read(".github/workflows/build.yml"), GITHUB_PUSH_EVIDENCE, false),
                "the GitHub pipeline must write the push evidence");
        assertEquals(
                Set.of(PUSH_EVIDENCE),
                gateCommands(read(".workflow/build.yml"), GITEE_PUSH_EVIDENCE, true),
                "the Gitee pipeline must write the push evidence");
        assertEquals(
                Set.of(VERSION_GATE),
                gateCommands(read(".github/workflows/build.yml"), GITHUB_VERSION_GATE, false),
                "the GitHub pipeline must run the version-bump gate");
        assertEquals(
                Set.of(VERSION_GATE),
                gateCommands(read(".workflow/build.yml"), GITEE_VERSION_GATE, true),
                "the Gitee pipeline must run the version-bump gate");

        assertTrue(
                github.size() >= 6,
                "the GitHub reader found " + github + ", below the six gate commands"
                        + " this was built against - the reader is broken, not the pipeline");
        assertTrue(gitee.size() >= 6, "the Gitee reader found " + gitee + ", below the six gate commands");
        assertEquals(
                github,
                gitee,
                "the two pipelines no longer run the same gates; only in GitHub " + difference(github, gitee)
                        + ", only in Gitee " + difference(gitee, github));
        assertTrue(
                github.stream().anyMatch(command -> command.contains("-Pstandalone")),
                "neither list contains the standalone gate: " + github);
        assertTrue(
                github.stream().anyMatch(command -> command.contains("-Pcluster")),
                "neither list contains the cluster gate: " + github);
    }

    /**
     * @param splitShell when true, a {@code &&}-joined shell line becomes its individual commands; the
     *        Gitee file writes the frontend job as one line while GitHub has one step per command
     */
    private static Set<String> gateCommands(String text, Pattern pattern, boolean splitShell) {
        Set<String> commands = new LinkedHashSet<>();
        for (String line : text.split("\n")) {
            Matcher matcher = pattern.matcher(line);
            if (!matcher.find()) {
                continue;
            }
            List<String> parts = new ArrayList<>();
            if (splitShell) {
                parts.addAll(List.of(matcher.group(1).split("&&")));
            } else {
                parts.add(matcher.group(1));
            }
            for (String part : parts) {
                String command = part.trim().replaceAll("\\s+", " ");
                if (command.isEmpty() || command.equals("cd ui") || command.startsWith("npm install -g")) {
                    continue;
                }
                commands.add(command);
            }
        }
        return commands;
    }

    private static Set<String> difference(Set<String> from, Set<String> minus) {
        Set<String> out = new LinkedHashSet<>(from);
        out.removeAll(minus);
        return out;
    }

    private static String read(String relative) throws IOException {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
    }
}
