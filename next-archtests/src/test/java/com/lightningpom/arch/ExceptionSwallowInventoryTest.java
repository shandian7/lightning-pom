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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A {@code catch (RuntimeException)} body must be visible, translating, or marked: it carries a log call,
 * a rethrow or an invocation that acts on the failure (a failure frame, a recovery, a registry update) -
 * or, if it genuinely does nothing because doing anything would be wrong, its comment says {@code swallow:}
 * followed by the reason. A silent body with no reason is how a root cause disappears between a machine
 * breaking and a human looking, and it is also how an audit-adjacent side effect vanishes unnoticed.
 *
 * <p>The rule is deliberately shape-based, not a registry: the justification lives in the code where the
 * reader needs it, the gate checks it in place, and deleting the reason deletes the pass. The survey behind
 * the initial marking read every one of the 166 main-source sites; the ones marked {@code swallow:}
 * are the boundaries where the exception was already delivered somewhere better - the reason reached the
 * caller, the ledger row was already written, the unit of work rolled both writes back together - and
 * logging there would only duplicate a line the system already said.
 *
 * <p>Two directions, like the other inventories. The module ratchets hold today's wide-catch counts so the
 * total only shrinks as sites are narrowed to concrete types, and the floors exist for the scanner rather
 * than the code.
 */
class ExceptionSwallowInventoryTest {

    /**
     * Per-module ceilings for main sources, resized 2026-12-20 after the service split. Only shrink.
     *
     * <p>next-platform-starter 1 -> 2 on 2026-12-21: the split moved {@code JdbcScriptTriggerStore} into the
     * shared starter, and its malformed-JSON row decode is a translating catch (it wraps in
     * {@code IllegalStateException} naming the stored row), not a swallow. The other clause is
     * {@code PushFileUseCase}'s failure recording.
     *
     * <p>next-pipeline-build 57 -> 60 on 2026-12-21: the split's cross-service clients added three translating
     * clauses (a malformed peer body and two stored-row decodes wrap in a named exception rather than swallow).
     *
     * <p>next-aigc 7 -> 10 on 2026-12-21: the Phase 10 batch migrated the remote execution clients in,
     * and their three clauses translate a malformed peer body or stream into a named gateway exception.
     *
     * <p>next-common 13 -> 15 on 2026-12-22: the split's cross-service {@code SagaCoordinator} adds two
     * visible wide catches. A failed forward step enters the reverse-compensation loop and rethrows the
     * original failure; a failed compensation is recorded to the ledger as COMPENSATION_FAILED and
     * suppressed on that original failure rather than replacing it. Neither hides a cause.
     *
     * <p>next-access-gateway 25 -> 29 and next-observability 7 -> 10 on 2026-12-21: the split's later batches
     * added edge/alert client clauses (malformed peer bodies and stream decodes), each translating rather than
     * swallowing; the counts are re-measured rather than estimated.
     *
     * <p>next-identity-access 8 -> 9 and next-common 15 -> 14 on 2026-12-23: the kernel migration moved the MFA
     * enrollment and credential-rotation use cases into this module, and their failure recording is a visible
     * clause (the cause is written to the audit ledger or wrapped in a named exception); the shared kernel lost
     * the same clauses as they left, which is why its own ceiling drops with them.
     */
    private static final Map<String, Integer> CEILINGS = Map.ofEntries(
            Map.entry("next-common", 14),
            Map.entry("next-platform-starter", 2),
            Map.entry("next-access-gateway", 29),
            Map.entry("next-identity-access", 9),
            Map.entry("next-asset-operations", 52),
            Map.entry("next-pipeline-build", 60),
            Map.entry("next-aigc", 10),
            Map.entry("next-observability", 10),
            Map.entry("next-system-config", 6),
            Map.entry("next-agent", 55),
            Map.entry("next-runner", 1));

    /** Scanner sanity: the modules above carried 232 catches on the split survey day. */
    private static final int TOTAL_FLOOR = 220;

    private static final Pattern CATCH = Pattern.compile("catch \\(RuntimeException");
    private static final Pattern LOGGED = Pattern.compile("LOG\\.|log\\.|LOGGER|logger|System\\.getLogger");
    private static final Pattern DOTTED_OR_NEW = Pattern.compile("\\b\\w+\\s*\\.\\s*\\w+\\s*\\(|\\bnew\\s+\\w+");
    private static final Pattern ANY_CALL = Pattern.compile("\\b(\\w+)\\s*\\(");

    /**
     * An action on the failure: a dotted call, a constructor, or a bare method call that is not a control
     * keyword - {@code failAll(batch, ...)} and {@code finish(tenant, ...)} act on the failure exactly as
     * much as {@code registry.fail(...)} does.
     */
    private static boolean invokes(String code) {
        if (DOTTED_OR_NEW.matcher(code).find()) {
            return true;
        }
        Matcher bare = ANY_CALL.matcher(code);
        while (bare.find()) {
            if (!CONTROL_KEYWORDS.contains(bare.group(1))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void everyRuntimeExceptionCatchIsVisibleTranslatingOrMarkedSwallow() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (String module : CEILINGS.keySet().stream().sorted().toList()) {
            int counted = countCatches(repoRoot().resolve(module).resolve("src/main"));
            counts.put(module, counted);
            total += counted;
        }

        assertTrue(
                total >= TOTAL_FLOOR,
                "only " + total + " catch (RuntimeException) clauses were found across main sources, below the"
                        + " floor of " + TOTAL_FLOOR + " - the walk or the body scan has broken, not the code");

        for (Map.Entry<String, Integer> ceiling : CEILINGS.entrySet()) {
            int counted = counts.get(ceiling.getKey());
            assertTrue(
                    counted <= ceiling.getValue(),
                    counted + " catch (RuntimeException) clauses in " + ceiling.getKey()
                            + "/src/main, above the ceiling of " + ceiling.getValue()
                            + " - narrow to the concrete types the code actually throws, or lower the ceiling"
                            + " here with the ledger citation for the shrink");
        }

        List<String> silent = new ArrayList<>();
        for (String module : CEILINGS.keySet().stream().sorted().toList()) {
            silent.addAll(silentSites(repoRoot().resolve(module).resolve("src/main")));
        }
        assertTrue(
                silent.isEmpty(),
                silent.size() + " catch (RuntimeException) bodies carry no log, no rethrow, no invocation and no"
                        + " swallow: marker: "
                        + silent
                        + " - either act on the failure (log it, translate it, recover from it)"
                        + " or, if doing anything is genuinely wrong, write the reason into the comment starting"
                        + " with swallow: so the next reader sees the judgement where the code is");

        System.out.println("[catch] total=" + total + " " + counts);
    }

    private static final Set<String> CONTROL_KEYWORDS =
            Set.of("if", "for", "while", "switch", "synchronized", "return");

    /** Occurrences of the wide catch across main sources; the per-module ratchet reads this number. */
    private static int countCatches(Path root) throws IOException {
        int count = 0;
        for (Path file : javaFiles(root)) {
            count += occurrences(Files.readString(file));
        }
        return count;
    }

    /** The sites the shape rule flags: bodies that are neither visible nor marked. */
    private static List<String> silentSites(Path root) throws IOException {
        List<String> silent = new ArrayList<>();
        for (Path file : javaFiles(root)) {
            String source = Files.readString(file);
            String name = file.getFileName().toString();
            Matcher finder = CATCH.matcher(source);
            while (finder.find()) {
                int line = 1;
                for (int i = 0; i < finder.start(); i++) {
                    if (source.charAt(i) == '\n') {
                        line++;
                    }
                }
                String body = bodyAfterClause(source, finder.end());
                if (body == null) {
                    continue;
                }
                String code = body.replaceAll("//[^\n]*", "").replaceAll("/\\*.*?\\*/", " ");
                if (!LOGGED.matcher(code).find()
                        && !code.contains("throw ")
                        && !invokes(code)
                        && !body.toLowerCase().contains("swallow")) {
                    silent.add(name + ":" + line + " \"" + code.strip().replaceAll("\\s+", " ") + "\"");
                }
            }
        }
        return silent;
    }

    /**
     * The body between the clause's opening brace and its matching close, scanned on the raw source with a
     * small lexer: string and char literals hold braces that belong to log format strings, and comments can
     * hold the swallow: marker this gate reads - neither may be allowed to move a brace.
     */
    private static String bodyAfterClause(String source, int from) {
        boolean inString = false;
        boolean inChar = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        int depth = 0;
        int bodyStart = -1;
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (c == '/' && next == '/') {
                inLineComment = true;
                i++;
                continue;
            }
            if (c == '/' && next == '*') {
                inBlockComment = true;
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == '\'') {
                inChar = true;
                continue;
            }
            if (c == '{') {
                depth++;
                if (bodyStart < 0) {
                    bodyStart = i;
                }
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(bodyStart + 1, i);
                }
            }
        }
        return null;
    }

    private static int occurrences(String source) {
        Matcher matcher = CATCH.matcher(source);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static Iterable<Path> javaFiles(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList();
        }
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
