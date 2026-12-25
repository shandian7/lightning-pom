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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * PermissionContext's test-fixture setters must not enter production code (JEP 506, JDK 25).
 *
 * <p>The context binds a permission snapshot with a ScopedValue on the four production paths: the servlet
 * filter, the batch dispatcher and the two public trigger doors. A ScopedValue has no setter, which is the
 * property that keeps a snapshot from leaking onto a pooled virtual thread. The {@code set}/{@code clear}
 * pair exists only because JUnit callbacks cannot wrap a test body in a structured scope - a fixture binds in
 * {@code @BeforeEach} and unbinds in {@code @AfterEach}, which is outside the call stack that could open a
 * scope. If production code starts using that pair, the guarantee is gone: a value set in one request can be
 * read by the next one on the same thread.
 *
 * <p>This test reads source text rather than bytecode because the distinction it guards is exactly source
 * level - the two methods are ordinary static calls, and only the package tells them apart. It floors the
 * test-side hits as well, so a broken walk cannot report zero violations by finding nothing at all.
 */
class PermissionScopeInventoryTest {

    private static final String SET = "PermissionContext.set(";
    private static final String CLEAR = "PermissionContext.clear()";

    @Test
    void noProductionCodeUsesTheTestFixtureSetters() throws IOException {
        List<String> violations = new ArrayList<>();
        int fixtures = 0;
        try (Stream<Path> roots = Files.list(repoRoot())) {
            for (Path root : roots.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path main = root.resolve("src/main");
                if (Files.isDirectory(main)) {
                    scan(main, SET, violations, null);
                    scan(main, CLEAR, violations, null);
                }
                Path test = root.resolve("src/test");
                if (Files.isDirectory(test)) {
                    int[] count = new int[1];
                    scan(test, SET, null, count);
                    scan(test, CLEAR, null, count);
                    fixtures += count[0];
                }
            }
        }
        System.out.println("[perm] productionViolations=" + violations.size() + " testFixtureCalls=" + fixtures);
        assertTrue(
                violations.isEmpty(), "the ScopedValue guarantee is lost if production uses a setter: " + violations);
        assertTrue(
                fixtures >= 10,
                "only " + fixtures + " test fixture calls found - the walk is wrong, not the production code");
    }

    /**
     * The other half of the guarantee: a class that asks the authorizer and then hands work to another thread
     * has to carry the snapshot across it. A {@code ScopedValue} does not cross a thread boundary, so a worker
     * that re-asks the authorizer with no binding reads nothing - which is a silent denial on one path while
     * every request-thread path stays green. Either form counts: {@code runWith}/{@code capture} wrap the
     * hand-off itself.
     */
    @Test
    void anAuthorizingClassThatHandsWorkToAnotherThreadCarriesItsSnapshot() throws IOException {
        Pattern handoff = Pattern.compile("new Thread\\(|\\.submit\\(|\\.execute\\(|CompletableFuture\\.");
        List<String> unwrapped = new ArrayList<>();
        int authorizingAsyncClasses = 0;
        try (Stream<Path> roots = Files.list(repoRoot())) {
            for (Path root : roots.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path main = root.resolve("src/main");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(main)) {
                    for (Path file : files.filter(Files::isRegularFile)
                            .filter(p -> p.toString().endsWith(".java"))
                            .toList()) {
                        String text = Files.readString(file, UTF_8);
                        if (!text.contains("RoleBasedAuthorizer")
                                || !handoff.matcher(text).find()) {
                            continue;
                        }
                        authorizingAsyncClasses++;
                        if (!text.contains("PermissionContext.runWith(")
                                && !text.contains("PermissionContext.capture(")) {
                            unwrapped.add(file.toString());
                        }
                    }
                }
            }
        }
        System.out.println(
                "[propagation] authorizingAsyncClasses=" + authorizingAsyncClasses + " unwrapped=" + unwrapped.size());
        assertTrue(
                authorizingAsyncClasses >= 2,
                "only " + authorizingAsyncClasses
                        + " authorizing classes hand work to another thread - the walk is wrong, not the tree");
        assertTrue(
                unwrapped.isEmpty(),
                "these classes ask the authorizer and hand work to another thread without carrying the"
                        + " snapshot: "
                        + unwrapped
                        + " - wrap the submitted task in PermissionContext.capture(...) (or runWith at the"
                        + " boundary), or the worker's second ask reads an unbound context and fails");
    }

    /** A full gate runs from the repo root; an isolated run may start in the archtests module itself. */
    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        return here;
    }

    private static void scan(Path root, String needle, List<String> violations, int[] count) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList()) {
                String text = Files.readString(file, UTF_8);
                int from = 0;
                while ((from = text.indexOf(needle, from)) >= 0) {
                    if (violations != null) {
                        violations.add(file + " has " + needle.trim());
                    }
                    if (count != null) {
                        count[0]++;
                    }
                    from += needle.length();
                }
            }
        }
    }
}
