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

import com.lightningpom.asset.controlplane.controller.CommandApi;
import com.lightningpom.platform.controlplane.controller.SessionView;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The current-state claims a reader relies on, checked against the tree instead of against memory.
 *
 * <p>The user's standing requirement is that no document may carry a stale claim. Most of that is prose and
 * cannot be decided by a machine, but four classes of it can: how many routes the controllers declare,
 * whether the two contracts name the same routes, whether the fields a read actually returns are the
 * fields its contract row lists, and whether the vocabulary a retired wire shape leaves behind has come
 * back as a bare claim. A line may name a retired symbol only beside its replacement, which is exactly the
 * forward-pointer shape.
 *
 * <p>One class was tried and dropped, and the reason is worth keeping: the console's screen count. Chinese
 * prose writes a count, a demonstrative and an ordinal with the same characters ("七屏", "这一屏", "第六屏"),
 * so a scan for a numeral before 屏 reads mostly demonstratives and reds on correct prose. An instrument
 * that false-reds teaches the next person to ignore the whole class, which is worse than not having it.
 *
 * <p>Scoping is deliberate and load-bearing. The public roadmap, API contracts and quality baseline are
 * current-state documents; internal delivery ledgers are not part of the public corpus. Only the roadmap's
 * current-capabilities section is read for summary counts.
 */
class DocCurrentStateInventoryTest {

    /** Digits, Chinese numerals and English words: the prose uses all three, and a reader that knows only
     * one of them reports "no claims" while the documents are full of them. */
    private static final String NUMBER = "(\\d+|[一二三四五六七八九十]+|One|Two|Three|Four|Five|Six|Seven|Eight|Nine|Ten)";

    private static final Pattern ROUTE_CLAIM_CN = Pattern.compile(NUMBER + " 条(?:是)?控制器");
    private static final Pattern ROUTE_CLAIM_EN = Pattern.compile(NUMBER + " controller entries");
    private static final Pattern MAPPING = Pattern.compile("@(?:Get|Post|Put|Delete|Patch)Mapping\\b");
    private static final Pattern DOC_ROUTE = Pattern.compile("`(?:GET|POST|PUT|DELETE|PATCH) (/api/v1/[^`]*)`");

    @Test
    void theRouteCountTheProseStatesIsTheCountOnTheControllers() throws IOException {
        int declared = countMappings();
        List<String> claims = new ArrayList<>();
        for (String doc : List.of("docs/API.md", "docs/API.en.md")) {
            claims.addAll(claims(read(doc), doc, ROUTE_CLAIM_CN, ROUTE_CLAIM_EN));
        }
        claims.addAll(
                claims(capabilityTable(), "docs/ROADMAP.md current capabilities", ROUTE_CLAIM_CN, ROUTE_CLAIM_EN));
        assertTrue(
                claims.size() >= 3,
                "only " + claims.size() + " route-count claims were read, below the 3"
                        + " this was built against - the instrument is broken, not the prose");
        for (String claim : claims) {
            int stated = numberOf(claim.substring(claim.indexOf('=') + 1));
            assertEquals(
                    declared,
                    stated,
                    claim + " - the controllers declare " + declared + " mappings; fix the sentence, not the code");
        }
    }

    @Test
    void bothContractsNameTheSameRoutes() throws IOException {
        Set<String> cn = routes(read("docs/API.md"));
        Set<String> en = routes(read("docs/API.en.md"));
        assertTrue(
                cn.size() >= 30,
                "only " + cn.size() + " routes were read out of the Chinese contract,"
                        + " below the 30 this was built against - the reader is broken, not the contract");
        assertEquals(
                cn,
                en,
                "the two contracts disagree: only in Chinese " + difference(cn, en) + ", only in English "
                        + difference(en, cn));
    }

    /**
     * The fields a command read returns are the fields its contract row lists. This is the shape that rotted
     * twice: a count reached the core record and the prose, but not the wire; and a wire field shipped while
     * both contract rows still described the old one. Reading the row rather than the whole file is what makes
     * a field listed under the wrong route a failure too.
     */
    @Test
    void everyFieldOfTheCommandReadsIsListedUnderItsOwnRoute() throws IOException {
        String cn = read("docs/API.md");
        String en = read("docs/API.en.md");
        record Check(String route, Class<?> view) {}
        List<Check> checks = List.of(
                new Check("GET /api/v1/agents/{agentId}/commands", CommandApi.RunningCommandsView.class),
                new Check(
                        "GET /api/v1/agents/{agentId}/commands/{commandId}/instruction",
                        CommandApi.FiledInstructionView.class),
                new Check("POST /api/v1/agents/{agentId}/commands/{commandId}/abort", CommandApi.AbortView.class),
                new Check("GET /api/v1/sessions", SessionView.class));
        for (Check check : checks) {
            List<String> fields = Arrays.stream(check.view().getRecordComponents())
                    .map(RecordComponent::getName)
                    .toList();
            assertTrue(
                    fields.size() >= 3,
                    check.view().getSimpleName() + " read back " + fields.size()
                            + " components - the reflection is broken, not the view");
            for (String doc : List.of("docs/API.md", "docs/API.en.md")) {
                String text = doc.endsWith("en.md") ? en : cn;
                // Only the response-shape cell, not the whole row: the notes column often names a field
                // while explaining it, and a whole-row scan would let a shape that dropped the field pass.
                String shape = responseCell(rowFor(text, check.route()), check.route());
                for (String field : fields) {
                    assertTrue(
                            shape.contains(field),
                            doc + " does not list " + field + " of "
                                    + check.view().getSimpleName() + " in the response shape of " + check.route()
                                    + "; that cell reads: " + shape);
                }
            }
        }
    }

    /**
     * A symbol the wire retired must not come back as a bare claim. {@code 6208735} replaced the
     * response-edge window with pagination; three documents still described the old window, and every
     * existing grammar read none of them. The excuse is local on purpose: a line may name a retired
     * symbol only when the same line names what replaced it, which is exactly the forward-pointer shape.
     *
     * <p>The type name is matched with word boundaries, not {@code contains}: {@code PageViewTest} is
     * the deleted test class, and a line recording its removal should not have to name {@code PageResult}
     * to stay green. Only the public top-level {@code docs/*.md} files are read.
     */
    @Test
    void retiredWireVocabularyAppearsOnlyBesideItsReplacement() throws IOException {
        record Retired(Pattern gone, String instead) {}
        List<Retired> retired = List.of(
                new Retired(Pattern.compile("\\bPageView\\b"), "PageResult"),
                new Retired(Pattern.compile("\\{items, truncated, total\\}"), "records, total, size, current, pages"),
                new Retired(Pattern.compile("sessions\\?limit"), "sessions?current"));
        List<String> bare = new ArrayList<>();
        Path docsDir = repositoryRoot().resolve("docs");
        try (Stream<Path> top = Files.list(docsDir);
                Stream<Path> design = Files.isDirectory(docsDir.resolve("design"))
                        ? Files.list(docsDir.resolve("design"))
                        : Stream.empty()) {
            for (Path file : Stream.concat(top, design)
                    .filter(path -> path.toString().endsWith(".md"))
                    .toList()) {
                for (String line :
                        Files.readString(file, StandardCharsets.UTF_8).split("\n")) {
                    for (Retired symbol : retired) {
                        if (symbol.gone().matcher(line).find() && !line.contains(symbol.instead())) {
                            bare.add(repositoryRoot().relativize(file) + " names "
                                    + symbol.gone().pattern() + " without " + symbol.instead() + ": " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue(bare.isEmpty(), String.join("\n", bare));
    }

    /**
     * A runbook that links a sibling which does not exist is worse than no link: the reader walks into it
     * during an incident. The check is only about relative {@code *.md} targets inside {@code docs/runbooks},
     * because that is the corpus the runbooks cross-reference.
     */
    @Test
    void everyRunbookLinkResolves() throws IOException {
        Path runbooks = repositoryRoot().resolve("docs/runbooks");
        List<String> broken = new ArrayList<>();
        try (Stream<Path> files = Files.list(runbooks)) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".md")).toList()) {
                for (String line :
                        Files.readString(file, StandardCharsets.UTF_8).split("\n")) {
                    Matcher link = RUNBOOK_LINK.matcher(line);
                    while (link.find()) {
                        String target = link.group(1);
                        if (target.indexOf('#') >= 0) {
                            target = target.substring(0, target.indexOf('#'));
                        }
                        if (!Files.exists(file.getParent().resolve(target))) {
                            broken.add(file.getFileName() + " -> " + target);
                        }
                    }
                }
            }
        }
        assertTrue(broken.isEmpty(), "broken runbook links:\n" + String.join("\n", broken));
    }

    /**
     * An environment variable a runbook tells the operator to set must exist somewhere in the shipped
     * configuration. This is the shape that already rotted once: {@code .env.example} carried
     * {@code LIGHTNINGPOM_REQUIRE_PASSWORD_CHANGE} while the application reads
     * {@code LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE}, so the published template
     * silently configured nothing. A key that is only ever spelled in prose drifts exactly this way.
     */
    @Test
    void configurationKeysNamedByTheRunbooksExist() throws IOException {
        Set<String> named = new TreeSet<>();
        Path runbooks = repositoryRoot().resolve("docs/runbooks");
        try (Stream<Path> files = Files.list(runbooks)) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".md")).toList()) {
                Matcher matcher = ENV_KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    named.add(matcher.group(0));
                }
            }
        }
        assertTrue(
                named.size() >= 8,
                "only " + named.size() + " LIGHTNINGPOM_* keys were read out of the runbooks,"
                        + " below the 8 this was built against - the scan is broken, not the prose");
        StringBuilder sources = new StringBuilder();
        for (String relative : CONFIGURATION_SOURCES) {
            Path path = repositoryRoot().resolve(relative);
            if (Files.isRegularFile(path)) {
                sources.append(Files.readString(path, StandardCharsets.UTF_8)).append('\n');
            } else if (Files.isDirectory(path)) {
                try (Stream<Path> walk = Files.walk(path)) {
                    for (Path file : walk.filter(item -> item.toString().endsWith(".sh")
                                    || item.toString().endsWith(".service"))
                            .toList()) {
                        sources.append(Files.readString(file, StandardCharsets.UTF_8))
                                .append('\n');
                    }
                }
            }
        }
        List<String> missing = named.stream()
                .filter(key -> !sources.toString().contains(key))
                .sorted()
                .toList();
        assertTrue(
                missing.isEmpty(),
                "these keys are named by a runbook but appear in no shipped configuration surface" + " ("
                        + String.join(", ", CONFIGURATION_SOURCES) + "): " + missing);
    }

    private static final Pattern RUNBOOK_LINK = Pattern.compile("\\]\\(([a-z0-9._-]+\\.md)(?:#[a-z0-9-]+)?\\)");
    private static final Pattern ENV_KEY = Pattern.compile("LIGHTNINGPOM_[A-Z0-9_]+");
    private static final List<String> CONFIGURATION_SOURCES = List.of(
            "next-access-gateway/src/main/resources/application.yml",
            "next-access-gateway/src/main/resources/application-cluster.yml",
            "next-identity-access/src/main/resources/application.yml",
            "next-identity-access/src/main/resources/application-cluster.yml",
            "next-asset-operations/src/main/resources/application.yml",
            "next-asset-operations/src/main/resources/application-cluster.yml",
            "next-pipeline-build/src/main/resources/application.yml",
            "next-pipeline-build/src/main/resources/application-cluster.yml",
            "next-aigc/src/main/resources/application.yml",
            "next-aigc/src/main/resources/application-cluster.yml",
            "next-observability/src/main/resources/application.yml",
            "next-observability/src/main/resources/application-cluster.yml",
            "next-system-config/src/main/resources/application.yml",
            "next-system-config/src/main/resources/application-cluster.yml",
            "next-audit-service/src/main/resources/application.yml",
            "next-audit-service/src/main/resources/application-cluster.yml",
            "compose.yaml",
            "Dockerfile",
            ".env.example",
            "next-dist/src/main/distribution/bin");

    private static int numberOf(String token) {
        if (token.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(token);
        }
        List<String> words = List.of("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten");
        int word = words.indexOf(token);
        if (word >= 0) {
            return word + 1;
        }
        String digits = "一二三四五六七八九";
        if (token.equals("十")) {
            return 10;
        }
        if (token.length() == 1) {
            int at = digits.indexOf(token.charAt(0));
            assertTrue(at >= 0, "unreadable numeral: " + token);
            return at + 1;
        }
        throw new AssertionError("compound Chinese numerals are not used by these documents: " + token);
    }

    /** The third column of a four-column contract row: route | params | response | notes. */
    private static String responseCell(String row, String route) {
        String[] cells = row.split("\\|");
        assertTrue(
                cells.length >= 5,
                "the contract row for " + route + " has " + (cells.length - 2)
                        + " columns, not the 4 this reader expects: " + row);
        return cells[3];
    }

    private static String rowFor(String text, String route) {
        for (String line : text.split("\n")) {
            if (line.contains("`" + route + "`")) {
                return line;
            }
        }
        throw new AssertionError("no contract row names " + route);
    }

    private static int countMappings() throws IOException {
        int total = 0;
        for (Path file : MainSources.javaFiles()) {
            String path = file.toString().replace('\\', '/');
            if (path.contains("/controlplane/controller/") && path.endsWith("Controller.java")) {
                total += count(MAPPING, Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        assertTrue(
                total >= 30,
                "only " + total + " mappings were read off the controllers, below the 30 this"
                        + " was built against - the scan is broken, not the API");
        return total;
    }

    private static List<String> claims(String text, String where, Pattern... patterns) {
        List<String> found = new ArrayList<>();
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                found.add(where + "=" + matcher.group(1));
            }
        }
        return found;
    }

    private static Set<String> routes(String text) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = DOC_ROUTE.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    private static Set<String> difference(Set<String> from, Set<String> minus) {
        Set<String> out = new LinkedHashSet<>(from);
        out.removeAll(minus);
        return out;
    }

    private static int count(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int n = 0;
        while (matcher.find()) {
            n++;
        }
        return n;
    }

    private static String capabilityTable() throws IOException {
        String text = read("docs/ROADMAP.md");
        int start = text.indexOf("## Current capabilities");
        int end = text.indexOf("## Explicit boundaries", start);
        return text.substring(start, end);
    }

    private static String read(String relative) throws IOException {
        return Files.readString(repositoryRoot().resolve(relative), StandardCharsets.UTF_8);
    }

    private static Path repositoryRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return root;
    }
}
