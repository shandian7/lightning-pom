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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every {@code ApplicationRunner} in the control plane carries an explicit phase: an {@code @Order} naming a
 * {@code StartupPhases} constant, either on the runner class or on the {@code @Bean} method that builds it.
 * Bean definition order is not a guarantee a first boot can lean on, and the phases exist so the timeline -
 * migration, pre-web bootstrap, seeds, operational work - is written in one place instead of remembered in
 * three.
 *
 * <p>{@code BootstrapAdminRunner} is deliberately absent from this gate: it is a {@code
 * SmartInitializingSingleton}, a different mechanism with its own reason (the web server must not be able to
 * answer before the bootstrap admin exists), and its javadoc carries that argument.
 *
 * <p>The floor exists for the scanner rather than the code: four runners were ordered when this gate
 * was written, and a walk that finds fewer has broken.
 */
class StartupPhaseInventoryTest {

    private static final int RUNNER_FLOOR = 4;

    private static final Pattern RUNNER = Pattern.compile("implements\\s+ApplicationRunner");
    private static final Pattern ORDER = Pattern.compile("@Order\\s*\\(\\s*StartupPhases\\.");

    /** A construction site, fully qualified or not: the @Bean methods here build runners by their FQN. */
    private static Pattern construction(String className) {
        return Pattern.compile("new\\s+[\\w.]*\\b" + className + "\\s*\\(");
    }

    @Test
    void everyApplicationRunnerCarriesAnExplicitPhase() throws IOException {
        List<Path> sources = MainSources.javaFiles();
        List<Path> runnerFiles = new ArrayList<>();
        List<String> runners = new ArrayList<>();
        for (Path file : sources) {
            String source = RepoTree.read(file);
            Matcher matcher = RUNNER.matcher(source);
            while (matcher.find()) {
                runners.add(file.getFileName().toString());
                runnerFiles.add(file);
            }
        }
        assertTrue(
                runners.size() >= RUNNER_FLOOR,
                "only " + runners.size() + " ApplicationRunner implementations were found, below the floor of "
                        + RUNNER_FLOOR + " - the walk has broken, not the code");

        List<String> unordered = new ArrayList<>();
        List<String> phases = new ArrayList<>();
        for (int index = 0; index < runners.size(); index++) {
            String runner = runners.get(index);
            Path file = runnerFiles.get(index);
            String className = runner.replace(".java", "");
            if (ORDER.matcher(RepoTree.read(file)).find()) {
                phases.add(className);
                continue;
            }
            boolean orderedAtConstruction = false;
            Pattern built = construction(className);
            for (Path sourceFile : sources) {
                String[] lines = RepoTree.read(sourceFile).split("\\R", -1);
                for (int i = 0; i < lines.length; i++) {
                    if (!built.matcher(lines[i]).find()) {
                        continue;
                    }
                    // The @Order must sit on the @Bean method that builds THIS runner - within a few lines
                    // above the construction. A file-level check would let one runner's annotation bless
                    // its unordered neighbour in the same configuration class, which is exactly how a
                    // mutation of one phase survived this gate's first draft.
                    boolean near = false;
                    for (int j = Math.max(0, i - 6); j < i; j++) {
                        if (ORDER.matcher(lines[j]).find()) {
                            near = true;
                            break;
                        }
                    }
                    if (near) {
                        orderedAtConstruction = true;
                        break;
                    }
                }
                if (orderedAtConstruction) {
                    break;
                }
            }
            if (orderedAtConstruction) {
                phases.add(className + " (at construction)");
            } else {
                unordered.add(className);
            }
        }

        assertTrue(
                unordered.isEmpty(),
                "ApplicationRunner implementations with no explicit phase: " + unordered
                        + " - put @Order(StartupPhases.<PHASE>) on the class or on the @Bean method that"
                        + " builds it, and add the phase to StartupPhases with its reason in the timeline"
                        + " javadoc");
        System.out.println("[phases] runners=" + runners.size() + " ordered=" + phases);
    }
}
