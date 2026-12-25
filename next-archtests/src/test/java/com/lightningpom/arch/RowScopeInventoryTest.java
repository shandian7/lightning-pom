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

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every list-shaped read on a {@code *Store} port in {@code next-core} is either row-scope carrying,
 * scoped through a parent resource, or registered in {@code row-scope-registry.tsv} with a reason.
 *
 * <p>The pushdown slice pushed {@link com.lightningpom.core.security.ResolvedScope} into the signatures of five
 * domains so that a caller who forgets the scope fails to compile, and {@code ScopeSql} turns the scope
 * into SQL once. That discipline was exemplary, not total: the survey behind this gate counted 59 further
 * list-shaped methods taking only {@code TenantId}, of which most are legitimately unscoped - parent-scoped
 * reads whose parent row was already authorized, worker and scheduler paths that run without a Principal,
 * platform domains that have no tenant row scope by design, tenant-config domains (roles, tenant variables)
 * where row scope does not apply - and a handful are Principal-reachable whole-tenant reads whose pushdown
 * is registered debt, each needing an owner column plus RBAC bootstrap seeding of the resource type before
 * {@code requireRows} can replace the bare {@code require}.
 *
 * <p>Three directions, like the other inventories. Forward: every list-shaped method is classified, and the
 * unregistered ones fail with the two ways out - push the scope in, or register with a reason. Backward:
 * every registry row must still match a real method, so a row whose method gained a scope parameter, moved
 * or died is removed in the same change (a stale row would otherwise bless a name nobody calls). Ratchet:
 * the {@code DEFERRED} count may only shrink - registering a new whole-tenant read is a visible diff and
 * this ceiling makes taking on that debt a decision, not a default.
 *
 * <p>Classification is mechanical and deliberately shallow: a parameter of type {@code ResolvedScope} makes
 * the method scope-carrying; a {@code UUID} or {@code AgentId} parameter makes it parent-scoped (the parent
 * row was authorized through {@code requireRow} upstream, so the child read inherits that check); anything
 * else must be registered. It cannot see which caller reaches a method, so the registry, not the parser,
 * carries the judgement - and a method whose only caller is a worker keeps its row until a caller check
 * says otherwise.
 */
class RowScopeInventoryTest {

    /**
     * The Principal-reachable whole-tenant reads registered as pushdown debt. Only shrinks. It was 7 at the
     * first survey; a later change closed all seven: three were pushed into the signature (ServiceDefinition,
     * CommandBatch, AgentLabel) and four were reclassified because they were never row-scoped debt (three
     * alert reads -> CONFIG, READ_ALERTS is ACTION_LEVEL; AgentUpgrade's cross-tenant fleet view -> PLATFORM).
     * Zero now means a new Principal-reachable whole-tenant read is a visible diff that must be justified here.
     */
    private static final int DEFERRED_CEILING = 0;

    /** The five domains the pushdown slice carried; losing one without a registry row is a silent regression. */
    private static final int SCOPE_FLOOR = 5;

    private static final String REGISTRY = "row-scope-registry.tsv";

    private static final Pattern RETURN_TYPE = Pattern.compile("\\b(?:List|Set|Map|PageResult|Stream)<");

    @Test
    void everyTenantScopedListReadIsScopeCarryingParentScopedOrRegistered() throws IOException {
        Map<String, Declaration> declarations = new HashMap<>();
        for (Path file : MainSources.javaFiles().stream()
                .filter(RowScopeInventoryTest::isStorePort)
                .sorted()
                .toList()) {
            for (Declaration declaration : declarations(file)) {
                Declaration previous = declarations.put(declaration.key(), declaration);
                assertTrue(
                        previous == null,
                        "two list-shaped declarations share the key " + declaration.key()
                                + " - widen the registry key (this gate keys on store and method name alone)");
            }
        }
        assertTrue(
                declarations.size() >= 40,
                "only " + declarations.size()
                        + " list-shaped store methods were found, a real tree declares more - the walk or the"
                        + " declaration scanner has broken");

        Map<String, RegistryRow> registry = readRegistry();
        List<Declaration> unregistered = new ArrayList<>();
        int scope = 0;
        int parent = 0;
        for (Declaration declaration : declarations.values()) {
            if (declaration.scopeCarrying()) {
                scope++;
            } else if (declaration.parentScoped()) {
                parent++;
            } else if (!registry.containsKey(declaration.key())) {
                unregistered.add(declaration);
            }
        }

        List<RegistryRow> stale = new ArrayList<>();
        for (RegistryRow row : registry.values()) {
            Declaration declaration = declarations.get(row.key());
            if (declaration == null) {
                stale.add(row);
            } else if (declaration.scopeCarrying() || declaration.parentScoped()) {
                stale.add(row);
            }
        }

        assertTrue(
                unregistered.isEmpty(),
                "list-shaped store methods that are neither scope-carrying nor parent-scoped and carry no"
                        + " registry row: "
                        + unregistered.stream()
                                .map(Declaration::describe)
                                .sorted()
                                .toList()
                        + " - either push ResolvedScope into the signature (and requireRows at the callers,"
                        + " with RBAC bootstrap scope rows for the resource type) or register the method in"
                        + " next-archtests/" + REGISTRY + " with a kind and a reason");
        assertTrue(
                stale.isEmpty(),
                "registry rows that no longer match an unclassified method (the method moved, died, or now"
                        + " carries a scope or a parent id, which is the shrink direction - delete the row in"
                        + " the same change): "
                        + stale.stream().map(RegistryRow::describe).sorted().toList());

        long deferred = registry.values().stream()
                .filter(row -> row.kind().equals("DEFERRED"))
                .count();
        assertTrue(
                deferred <= DEFERRED_CEILING,
                deferred + " DEFERRED rows are registered, above the ceiling of " + DEFERRED_CEILING
                        + " - a Principal-reachable whole-tenant read is pushdown debt and taking on more of it"
                        + " is a decision, not a default: push the scope in instead, or raise this ceiling here"
                        + " with the reason and the ledger citation");
        assertTrue(
                scope >= SCOPE_FLOOR,
                "only " + scope + " list-shaped methods carry ResolvedScope, below the floor of " + SCOPE_FLOOR
                        + " - one of the domains the pushdown carried has lost its signature scope");

        long feeder = count(registry, "FEEDER");
        long system = count(registry, "SYSTEM");
        long platform = count(registry, "PLATFORM");
        long aggregate = count(registry, "AGGREGATE");
        long config = count(registry, "CONFIG");
        System.out.println("[rowscope] ports=52 methods=" + declarations.size() + " scope=" + scope
                + " parent=" + parent + " registered=" + registry.size() + " (feeder=" + feeder
                + " deferred=" + deferred + " system=" + system + " platform=" + platform
                + " aggregate=" + aggregate + " config=" + config + ")");
    }

    /**
     * The other half of the guarantee: a scope-carrying signature only means something if the callers pass a
     * scope value. A literal, a {@code null}, an inline-built scope, or a tenant-shaped identifier in the
     * scope slot is a caller that never went through {@code requireRows} - and signatures alone cannot see
     * it. JavaParser supplies the real argument-to-parameter mapping (arity first, then the recorded slot);
     * text matching cannot, and the heuristics it invites are false positives wearing a gate's clothes.
     */
    @Test
    void everyCallerPassesAScopeValueIntoTheScopeSlot() throws IOException {
        Map<String, List<int[]>> shapes = new HashMap<>();
        for (Path file : MainSources.javaFiles().stream()
                .filter(RowScopeInventoryTest::isStorePort)
                .sorted()
                .toList()) {
            for (Declaration declaration : declarations(file)) {
                if (declaration.scopeCarrying()) {
                    shapes.computeIfAbsent(declaration.method(), key -> new ArrayList<>())
                            .add(new int[] {declaration.paramCount(), declaration.scopeIndex()});
                }
            }
        }
        assertFalse(shapes.isEmpty(), "no scope-carrying list read was found - the declaration scan has broken");

        // The tree uses modern Java (pattern instanceof, unnamed variables), so the parser runs at the
        // newest language level this build offers.
        JavaParser parser =
                new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_26));
        List<String> refusals = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> roots = Files.list(repoRoot())) {
            for (Path root : roots.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path main = root.resolve("src/main");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> sources = Files.walk(main)) {
                    for (Path source : sources.filter(path -> path.toString().endsWith(".java"))
                            .toList()) {
                        CompilationUnit unit = parser.parse(source)
                                .getResult()
                                .orElseThrow(() -> new IllegalStateException("cannot parse " + source));
                        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                            List<int[]> candidates = shapes.get(call.getNameAsString());
                            if (candidates == null) {
                                continue;
                            }
                            int arity = call.getArguments().size();
                            for (int[] shape : candidates) {
                                if (shape[0] != arity || shape[1] >= arity) {
                                    continue;
                                }
                                checked++;
                                String refusal = refusal(call.getArgument(shape[1]));
                                if (refusal != null) {
                                    refusals.add(source + " " + call + " -> " + refusal);
                                }
                            }
                        }
                    }
                }
            }
        }
        System.out.println("[rowscope-callers] methods=" + shapes.size() + " checkedCalls=" + checked + " refusals="
                + refusals.size());
        assertTrue(
                checked > 40,
                "only " + checked
                        + " scope-slot arguments were examined across the tree - the parse walk is wrong"
                        + ", not the tree");
        assertTrue(
                refusals.isEmpty(),
                "these calls put something other than a scope value in the scope slot:\n"
                        + String.join("\n", refusals.stream().limit(25).toList()));
    }

    private static String refusal(Expression argument) {
        if (argument instanceof NullLiteralExpr) {
            return "null is not a scope";
        }
        if (argument instanceof LiteralExpr) {
            return "a literal is not a scope: " + argument;
        }
        if (argument instanceof ObjectCreationExpr creation
                && creation.getType().getNameAsString().equals("ResolvedScope")) {
            return "an inline-built scope bypasses requireRows";
        }
        if (argument instanceof NameExpr name
                && name.getNameAsString().toLowerCase().contains("tenant")
                && !name.getNameAsString().toLowerCase().contains("scope")) {
            return "a tenant-named value where a scope belongs: " + name;
        }
        return null;
    }

    private record Declaration(String store, String method, String params) {
        String key() {
            return store + "." + method;
        }

        boolean scopeCarrying() {
            return params.contains("ResolvedScope");
        }

        boolean parentScoped() {
            return !scopeCarrying() && (params.contains("UUID") || params.contains("AgentId"));
        }

        int paramCount() {
            return splitParams().length;
        }

        int scopeIndex() {
            String[] parts = splitParams();
            for (int index = 0; index < parts.length; index++) {
                if (parts[index].contains("ResolvedScope")) {
                    return index;
                }
            }
            return -1;
        }

        private String[] splitParams() {
            if (params.isEmpty()) {
                return new String[0];
            }
            List<String> parts = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            int generics = 0;
            for (char character : params.toCharArray()) {
                if (character == '<') {
                    generics++;
                } else if (character == '>') {
                    generics--;
                }
                if (character == ',' && generics == 0) {
                    parts.add(current.toString().trim());
                    current.setLength(0);
                } else {
                    current.append(character);
                }
            }
            parts.add(current.toString().trim());
            return parts.toArray(new String[0]);
        }

        String describe() {
            return key() + "(" + params + ")";
        }
    }

    private record RegistryRow(String store, String method, String kind, String reason) {
        String key() {
            return store + "." + method;
        }

        String describe() {
            return key() + " [" + kind + "] " + reason;
        }
    }

    /**
     * The pipeline aggregate was split along its consumers, so its read faces ({@code *Queries}) and write
     * faces ({@code *Writer}) are store ports too; a list-shaped read on any of them is the same tenant-scoped
     * surface the registry exists to classify.
     */
    private static boolean isStorePort(Path file) {
        String name = file.getFileName().toString();
        boolean storeLike =
                name.endsWith("Store.java") || name.endsWith("Queries.java") || name.endsWith("Writer.java");
        // Cross-service client ports reuse a few store names (BuildConfigStore, ScriptStore, ...); they are
        // transport contracts rather than the persistence ports this gate classifies, and their tenant-wide
        // reads are bounded by the owning service's own checks.
        String path = file.toString().replace('\\', '/');
        if (!storeLike || path.contains("/client/")) {
            return false;
        }
        // JDBC/in-memory implementations moved next to their ports after the split; only the port interface
        // itself is classified here, never its implementation's helper methods.
        String simple = name.substring(0, name.length() - ".java".length());
        return RepoTree.read(file).contains("interface " + simple);
    }

    /**
     * Declarations only: after the return type's closing {@code >} the scanner expects whitespace, a name
     * and an opening paren - a local variable ({@code List<X> all = list(...)}) breaks the shape at the
     * {@code =}, a parameter-position generic ({@code ... List<String> commandIds, ...}) breaks it at the
     * comma, and a constructor call breaks it because no name precedes the paren.
     */
    private static List<Declaration> declarations(Path file) throws IOException {
        String source = stripComments(Files.readString(file));
        String store = file.getFileName().toString().replace(".java", "");
        List<Declaration> found = new ArrayList<>();
        Matcher start = RETURN_TYPE.matcher(source);
        while (start.find()) {
            int genericsOpen = start.end() - 1;
            int genericsClose = matchingBracket(source, genericsOpen);
            if (genericsClose < 0 || braceDepth(source, genericsOpen) != 1) {
                continue;
            }
            Matcher shape = Pattern.compile("\\s+(\\w+)\\s*\\(")
                    .matcher(source)
                    .region(genericsClose + 1, Math.min(source.length(), genericsClose + 200));
            if (!shape.lookingAt()) {
                continue;
            }
            int paramsOpen = shape.end() - 1;
            int paramsClose = source.indexOf(')', paramsOpen);
            if (paramsClose < 0) {
                continue;
            }
            String params = source.substring(paramsOpen + 1, paramsClose)
                    .replaceAll("\\s+", " ")
                    .trim();
            found.add(new Declaration(store, shape.group(1), params));
            start = RETURN_TYPE.matcher(source).region(paramsClose, source.length());
        }
        return found;
    }

    private static int matchingBracket(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Members of the port interface itself sit at brace depth 1; the anonymous implementations inside
     * default method bodies (MetricHistoryStore's fallback, for one) sit deeper and would otherwise
     * declare the same method twice under the same key.
     */
    private static int braceDepth(String source, int index) {
        int depth = 0;
        for (int i = 0; i < index; i++) {
            if (source.charAt(i) == '{') {
                depth++;
            } else if (source.charAt(i) == '}') {
                depth--;
            }
        }
        return depth;
    }

    private static Map<String, RegistryRow> readRegistry() throws IOException {
        Map<String, RegistryRow> registry = new HashMap<>();
        Path path = repoRoot().resolve("next-archtests").resolve(REGISTRY);
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            String[] columns = trimmed.split("\\t", -1);
            String kind = columns[2];
            if (columns.length != 4
                    || !List.of("FEEDER", "DEFERRED", "SYSTEM", "PLATFORM", "AGGREGATE", "CONFIG")
                            .contains(kind)) {
                throw new IllegalStateException(
                        "registry row is not store<TAB>method<TAB>kind<TAB>reason with a known kind: " + line);
            }
            RegistryRow row = new RegistryRow(columns[0], columns[1], kind, columns[3]);
            assertTrue(registry.put(row.key(), row) == null, "the registry declares " + row.key() + " twice");
        }
        return registry;
    }

    private static long count(Map<String, RegistryRow> registry, String kind) {
        return registry.values().stream().filter(row -> row.kind().equals(kind)).count();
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
