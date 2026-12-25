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
package com.lightningpom.contract.surface;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The contract must name every route the code exposes. The route walkthrough pins the code
 * surface; this pins the prose against it, so a route documented nowhere cannot hide behind a green walkthrough.
 *
 * <p>Matching forgives two cosmetic differences that are not missing documentation: the route tables write a
 * route either combined ({@code `VERB /path`}) or split across two cells ({@code `VERB` | `/path`}), and a path
 * placeholder may be named differently in prose than in the annotation ({@code {id}} vs {@code {assetId}}).
 * Placeholders are normalized to {@code {}} so the check is about the route's structure, not its spelling.
 */
class ContractRouteCoverageTest {

    @Test
    void everyControllerRouteIsNamedInBothContracts() throws IOException {
        Path root = root();
        String zh = normalize(Files.readString(root.resolve("docs/API.md"), StandardCharsets.UTF_8));
        String en = normalize(Files.readString(root.resolve("docs/API.en.md"), StandardCharsets.UTF_8));
        List<String> routes = RestSurfaceInventoryTest.routesOf(RestSurfaceInventoryTest.controllers());

        List<String> missingZh =
                routes.stream().filter(route -> !named(zh, route)).toList();
        List<String> missingEn =
                routes.stream().filter(route -> !named(en, route)).toList();

        assertTrue(missingZh.isEmpty(), () -> "controller routes absent from docs/API.md: " + missingZh);
        assertTrue(missingEn.isEmpty(), () -> "controller routes absent from docs/API.en.md: " + missingEn);
    }

    /**
     * The other direction: a route a contract names and no controller serves is a ghost - a console
     * call that 404s on a route the document promised. The route walkthrough lists the controller side;
     * this reads the two contracts' table rows and subtracts it. Only the logout route is exempt: Spring
     * Security registers it, not a controller, and both contracts name it deliberately.
     */
    @Test
    void everyRouteTheContractsNameBelongsToAController() throws IOException {
        Path root = root();
        Set<String> documented = new TreeSet<>();
        documented.addAll(documentedRoutes(Files.readString(root.resolve("docs/API.md"), StandardCharsets.UTF_8)));
        documented.addAll(documentedRoutes(Files.readString(root.resolve("docs/API.en.md"), StandardCharsets.UTF_8)));
        documented.remove("POST /api/v1/logout");
        assertTrue(
                documented.size() >= 100,
                "the contracts yielded only " + documented.size() + " routes; the reader is broken, not the docs");

        Set<String> declared = new TreeSet<>();
        for (String route : RestSurfaceInventoryTest.routesOf(RestSurfaceInventoryTest.controllers())) {
            declared.add(normalize(route));
        }

        documented.removeAll(declared);
        assertTrue(
                documented.isEmpty(),
                () -> "routes documented in a contract but served by no controller: " + documented);
    }

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH");

    private static Set<String> documentedRoutes(String text) {
        Set<String> routes = new TreeSet<>();
        for (String line : normalize(text).split("\\n")) {
            if (!line.startsWith("|")) {
                continue;
            }
            List<String> tokens = backticked(line);
            for (int index = 0; index < tokens.size(); index++) {
                String token = tokens.get(index);
                int space = token.indexOf(' ');
                if (space > 0 && METHODS.contains(token.substring(0, space))) {
                    String path = token.substring(space + 1).trim();
                    int query = path.indexOf('?');
                    if (query >= 0) {
                        path = path.substring(0, query);
                    }
                    if (path.startsWith("/api/")) {
                        routes.add(token.substring(0, space) + " " + path);
                    }
                } else if (METHODS.contains(token) && index + 1 < tokens.size()) {
                    String path = tokens.get(index + 1).trim();
                    int query = path.indexOf('?');
                    if (query >= 0) {
                        path = path.substring(0, query);
                    }
                    if (path.startsWith("/api/")) {
                        routes.add(token + " " + path);
                    }
                }
            }
        }
        return routes;
    }

    private static List<String> backticked(String line) {
        List<String> tokens = new ArrayList<>();
        int open = line.indexOf('`');
        while (open >= 0) {
            int close = line.indexOf('`', open + 1);
            if (close < 0) {
                break;
            }
            tokens.add(line.substring(open + 1, close));
            open = line.indexOf('`', close + 1);
        }
        return tokens;
    }

    private static boolean named(String normalizedDoc, String route) {
        String normalized = normalize(route);
        int space = normalized.indexOf(' ');
        String verb = normalized.substring(0, space);
        String path = normalized.substring(space + 1);
        return normalizedDoc.contains(normalized) || normalizedDoc.contains("`" + verb + "` | `" + path + "`");
    }

    private static String normalize(String text) {
        return text.replaceAll("\\{[^}]+\\}", "{}");
    }

    private static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isRegularFile(here.resolve("docs/API.md")) ? here : here.getParent();
        assertTrue(
                root != null && Files.isRegularFile(root.resolve("docs/API.md")), "cannot locate docs/ from " + here);
        return root;
    }
}
