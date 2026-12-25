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

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ActionCatalog;
import com.lightningpom.core.security.ResourceType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The action catalog is the one registry answering "which resource and which tables does this permission
 * touch", and this gate keeps it from drifting off the tree it describes.
 *
 * <p>Three directions. Coverage: every {@link Action} constant has an entry - the catalog throws on lookup
 * when one is missing, and the size check here catches a dropped entry before any use case does. Tables:
 * every table name a catalog entry lists must exist as a created table in the migrations, so a renamed table
 * breaks this gate instead of silently describing a ghost. Call sites: every {@code requireRows} or
 * {@code requireRow} call in the core use cases pairs an action with a resource type, and each pairing must
 * be the one the catalog declares - this is the drift the registry exists to stop, a use case quietly
 * row-scoping an action the catalog calls action-level, or pairing a scope the catalog never heard of. The
 * scanner resolves each file's {@code static final Action ACTION = Action.X} alias as well as the literal
 * enum name, because most use cases spell the action once and then pass the constant.
 *
 * <p>Diagnosed, not asserted, in the other direction: a catalog {@code ROW_SCOPED} entry whose call sites
 * disappeared would mean the row scope went decorative. That shows in the printed summary; making it fail is
 * deliberate step for a later pass, once the row-scope pushdown of the remaining domains (the registry's
 * DEFERRED rows) has settled where each action's sites will live.
 */
class ActionCatalogInventoryTest {

    private static final Pattern PAIRED_CALL = Pattern.compile("(requireRows|requireRow)");
    /** Either the enum literal or the file-local {@code ACTION} constant a use case declares. */
    private static final Pattern PAIR =
            Pattern.compile("((?:Action\\.[A-Z_]+)|[A-Za-z_][A-Za-z0-9_]*)\\s*,\\s*ResourceType\\.([A-Z_]+)");

    private static final Pattern ACTION_ALIAS = Pattern.compile(
            "(?:public\\s+)?static\\s+final\\s+Action\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*Action\\.([A-Z_]+)\\s*;");
    private static final Pattern CREATE_TABLE = Pattern.compile("CREATE TABLE (?:IF NOT EXISTS )?([a-z_]+)");

    @Test
    void theCatalogCoversEveryActionAndMatchesItsCallSites() throws IOException {
        Action[] actions = Action.values();
        assertEquals(
                actions.length,
                ActionCatalog.all().size(),
                "the catalog holds " + ActionCatalog.all().size() + " entries for " + actions.length
                        + " actions - a constant was added without registering it");

        Set<String> tables = createdTables();
        List<String> ghostTables = new ArrayList<>();
        for (Map.Entry<Action, ActionCatalog.Entry> entry : ActionCatalog.all()) {
            for (String table : entry.getValue().tables()) {
                if (!tables.contains(table)) {
                    ghostTables.add(entry.getKey() + " -> " + table);
                }
            }
        }
        assertTrue(
                ghostTables.isEmpty(),
                "catalog entries name tables the migrations never create: " + ghostTables
                        + " - fix the name or the entry; the catalog describes real rows");

        Map<String, Set<String>> callSitePairs = pairedCallSites();
        List<String> drift = new ArrayList<>();
        for (Map.Entry<String, Set<String>> pair : callSitePairs.entrySet()) {
            Action action = Action.valueOf(pair.getKey());
            ActionCatalog.Entry entry = ActionCatalog.of(action);
            for (String resource : pair.getValue()) {
                if (entry.shape() != ActionCatalog.Shape.ROW_SCOPED
                        || !entry.rowScopes().contains(ResourceType.valueOf(resource))) {
                    drift.add(pair.getKey() + " paired with " + resource + " at a call site, but the catalog"
                            + " declares " + entry.shape() + " with scopes " + entry.rowScopes());
                }
            }
        }
        assertTrue(
                drift.isEmpty(),
                "call sites pair actions with resources the catalog does not declare: " + drift
                        + " - the catalog is the source of truth: update it in the same change as the call"
                        + " site, or move the call site back");
        assertTrue(
                callSitePairs.size() >= 34,
                "only " + callSitePairs.size() + " (action, resource) pairings were extracted from the core"
                        + " use cases, below the floor of 34 - the scanner has broken, not the code");

        List<String> decorative = new ArrayList<>();
        for (Map.Entry<Action, ActionCatalog.Entry> entry : ActionCatalog.all()) {
            if (entry.getValue().shape() == ActionCatalog.Shape.ROW_SCOPED
                    && !callSitePairs.containsKey(entry.getKey().name())) {
                decorative.add(entry.getKey().name());
            }
        }
        int rowScoped = 0;
        int actionLevel = 0;
        int platform = 0;
        int tableCount = 0;
        for (ActionCatalog.Entry entry :
                ActionCatalog.all().stream().map(Map.Entry::getValue).toList()) {
            switch (entry.shape()) {
                case ROW_SCOPED -> rowScoped++;
                case ACTION_LEVEL -> actionLevel++;
                case PLATFORM -> platform++;
            }
            tableCount += entry.tables().size();
        }
        System.out.println("[catalog] actions=" + actions.length + " rowScoped=" + rowScoped
                + " actionLevel=" + actionLevel + " platform=" + platform + " tables=" + tableCount
                + " callSitePairs=" + callSitePairs.size() + " decorativeRowScopes=" + decorative);
    }

    /** Every (action, resource type) pairing a requireRows/requireRow call site passes today. */
    private static Map<String, Set<String>> pairedCallSites() throws IOException {
        Map<String, Set<String>> pairs = new HashMap<>();
        for (Path file : MainSources.javaFiles()) {
            {
                String source = Files.readString(file);
                Map<String, String> aliases = new HashMap<>();
                Matcher alias = ACTION_ALIAS.matcher(source);
                while (alias.find()) {
                    aliases.put(alias.group(1), alias.group(2));
                }
                Matcher call = PAIRED_CALL.matcher(source);
                while (call.find()) {
                    String arguments = balancedArguments(source, call.end());
                    if (arguments == null) {
                        continue;
                    }
                    Matcher pair = PAIR.matcher(arguments);
                    while (pair.find()) {
                        String token = pair.group(1);
                        String action =
                                token.startsWith("Action.") ? token.substring("Action.".length()) : aliases.get(token);
                        if (action == null) {
                            continue;
                        }
                        pairs.computeIfAbsent(action, _ -> new HashSet<>()).add(pair.group(2));
                    }
                }
            }
        }
        return pairs;
    }

    /** The argument text of the call whose name ends at {@code from}, or null off the end of the file. */
    private static String balancedArguments(String source, int from) {
        int open = source.indexOf('(', from);
        if (open < 0) {
            return null;
        }
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return source.substring(open + 1, i);
                }
            }
        }
        return null;
    }

    private static Set<String> createdTables() throws IOException {
        Set<String> tables = new HashSet<>();
        Path migrations = repoRoot().resolve("next-platform-starter/src/main/resources/db/migration/sqlite");
        try (Stream<Path> files = Files.walk(migrations)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".sql"))
                    .toList()) {
                Matcher matcher = CREATE_TABLE.matcher(Files.readString(file));
                while (matcher.find()) {
                    tables.add(matcher.group(1));
                }
            }
        }
        return tables;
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
