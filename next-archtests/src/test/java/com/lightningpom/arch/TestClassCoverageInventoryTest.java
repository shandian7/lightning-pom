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
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * Every class that writes a test has to be selected by one of the two full delivery gates.
 *
 * <p>{@code ConditionalTestInventoryTest} owns the other half of the same question: which classes may
 * step aside, and to what run their claim is deferred. This one owns the silence that no skip
 * produces - a class that is never asked at all. A one-off hand comparison answered it once, comparing
 * the source tree with two gate logs (86 / 86, empty difference both ways), and the comparison was
 * deliberately left as a wrap-up action because nothing in the build knew the set. A later pass
 * supplied the failure this makes impossible: a comment swallowed three cases while both full gates
 * stayed green, because a class that stops declaring tests simply drops out of the discovery.
 *
 * <p>The gates are read, not copied. The module list, each module's surefire and failsafe
 * executions, the include and exclude patterns and the {@code excludedGroups} of both profiles all
 * come from the poms; the only constants here are the two plugins' documented default includes and
 * the names of the two delivery gates. A tag is therefore checked against the vocabulary the poms
 * actually filter - a typo selects no gate, and a tag in a module that never filters tags is
 * decoration of the kind an earlier cleanup removed.
 *
 * <p>Failsafe belongs here for the same reason surefire does: it runs inside the same
 * {@code mvn verify} the two profiles drive, and a class that only failsafe selects is still a class
 * a full gate runs. Reading surefire alone is what let the contract module's end-to-end suites sit
 * outside every claim while the failsafe configuration had no object at all.
 *
 * <p>Two directions, like the other inventories here. Forward: every class that declares a test,
 * directly or through inheritance, must be selected by the standalone gate or the cluster gate.
 * Backward: every file named like a test must still declare or inherit one, so deleting the last
 * {@code @Test} (or commenting it out) is a build failure rather than a quiet disappearance. The
 * front-end suite is out of scope on purpose: it is vitest behind its own opt-in gate, and whether
 * that gate belongs in the default four is an open product question, not a fact about Java tests.
 */
class TestClassCoverageInventoryTest {

    /** Surefire's documented defaults, the only pattern set a pom that says nothing gets. */
    private static final List<String> DEFAULT_INCLUDES =
            List.of("**/Test*.java", "**/*Test.java", "**/*Tests.java", "**/*TestCase.java");

    private static final Pattern TEST_ANNOTATION = Pattern.compile(
            "^\\s*@(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\\b", Pattern.MULTILINE);
    private static final Pattern ARCH_TEST = Pattern.compile("^\\s*@ArchTest\\b", Pattern.MULTILINE);
    private static final Pattern CLASS_DECLARATION = Pattern.compile(
            "^\\s*(?:(?:public|protected|private|static|final|abstract|strictfp)\\s+)*class\\s+(\\w+)",
            Pattern.MULTILINE);
    private static final Pattern ABSTRACT_DECLARATION =
            Pattern.compile("^\\s*(?:public\\s+)?abstract\\s+class\\s+(\\w+)", Pattern.MULTILINE);
    private static final Pattern TAG = Pattern.compile("@Tag\\(\"([^\"]+)\"\\)");
    private static final Pattern GROUP_TOKEN = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern XML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    @Test
    void everyTestClassIsSelectedByAtLeastOneFullGate() {
        Analysis analysis = analyse();
        List<String> unselected = new ArrayList<>();
        for (Source source : analysis.candidates()) {
            boolean selected = analysis.gates().stream()
                    .anyMatch(gate -> gate.modules().contains(source.module())
                            && selected(source, gate.executions(), analysis.tagsOf(source)));
            if (!selected) {
                unselected.add(source.module() + "/" + source.className() + " " + analysis.tagsOf(source));
            }
        }
        assertTrue(
                unselected.isEmpty(),
                "these classes declare tests but neither full delivery gate would"
                        + " select them - rename the class into surefire's includes, add it to a gate's includes, or"
                        + " fix the tag that hides it: " + unselected);
    }

    /**
     * The backward direction, and the one the later pass paid for: a test-shaped file whose last case
     * is commented out is not an empty class to the build, it is a class nobody discovers. A base
     * class belongs in this tree too, but then it is named like one rather than like a test.
     */
    @Test
    void everyTestShapedFileStillDeclaresOrInheritsATest() {
        Analysis analysis = analyse();
        assertTrue(
                analysis.missingTests().isEmpty(),
                "test-shaped files that no longer carry a test; every"
                        + " gate would stay green while the class disappeared (restore the test, delete the file,"
                        + " or name the base class without the Test suffix): " + analysis.missingTests());
    }

    @Test
    void everyDeliveryTagIsOneTheGatesActuallyRead() {
        Analysis analysis = analyse();
        assertTrue(
                analysis.knownTags().size() >= 2,
                "the gate poms filter only " + analysis.knownTags()
                        + " - the two delivery tags every tagged slice is written against are no longer both there");
        List<String> unknown = new ArrayList<>();
        for (Source source : analysis.candidates()) {
            for (String tag : analysis.tagsOf(source)) {
                if (!analysis.knownTags().contains(tag)) {
                    unknown.add(source.module() + "/" + source.className() + " carries " + tag
                            + ", which no gate pom filters");
                }
            }
        }
        assertTrue(
                unknown.isEmpty(),
                "delivery tags that select nothing (a typo, or the gate pom was not" + " updated with the tag): "
                        + unknown);
    }

    /**
     * A known tag is not enough: an earlier cleanup removed one that sat in a module which never filtered
     * tags, so it decided nothing. The witness here is the selection itself: a tag has to be a decision
     * some full gate actually makes - either it changes what the gate picks up, or the gate selects the
     * class by it.
     *
     * <p>The two halves are not redundant since the standalone-delivery suites started running on the
     * cluster classpath too. There, dropping the tag no longer changes the cluster gate's choice (the
     * exclusion is gone), but the tag is still the reason the standalone gate executes them and the
     * cluster gate admits them; calling that decoration would punish exactly the sharing this tree moved
     * towards. A typo or an unread tag still decides nothing anywhere and still lands here.
     */
    @Test
    void everyDeliveryTagActuallyDecidesSomethingAtAGate() {
        Analysis analysis = analyse();
        List<String> decorative = new ArrayList<>();
        for (Source source : analysis.candidates()) {
            Set<String> tags = analysis.tagsOf(source);
            if (tags.isEmpty() || !analysis.knownTags().containsAll(tags)) {
                continue;
            }
            boolean changesSelection = false;
            boolean selectedByAGate = false;
            for (Gate gate : analysis.gates()) {
                if (!gate.modules().contains(source.module())) {
                    continue;
                }
                boolean withTags = selected(source, gate.executions(), tags);
                boolean without = selected(source, gate.executions(), Set.of());
                if (withTags != without) {
                    changesSelection = true;
                }
                if (withTags) {
                    selectedByAGate = true;
                }
            }
            if (!changesSelection && !selectedByAGate) {
                decorative.add(source.module() + "/" + source.className() + " " + tags);
            }
        }
        assertTrue(
                decorative.isEmpty(),
                "tags that do not move their class out of any full gate - the tag is"
                        + " decoration, not a delivery decision: " + decorative);
    }

    /**
     * The ruler's own boundary: this account understands plain comma-separated tag names, because
     * that is what the two gate poms say. A richer surefire group expression would silently change
     * what runs while every claim above kept reading the expression as a name, so it has to be
     * argued in here first.
     */
    @Test
    void everyGroupExpressionIsAPlainTagName() {
        Analysis analysis = analyse();
        assertTrue(
                analysis.unsupportedGroups().isEmpty(),
                "group expressions this account cannot read;"
                        + " extend the reader before using them, or a class slips through a filter nobody models: "
                        + analysis.unsupportedGroups());
    }

    @Test
    void noPomTurnsTheFullGatesTestsOff() {
        Analysis analysis = analyse();
        assertTrue(
                analysis.skippedPoms().isEmpty(),
                "these poms turn tests off, and the two full gates are the" + " denominator of every claim here: "
                        + analysis.skippedPoms());
    }

    /**
     * The frontend gate's browser case is a switch rather than an annotation: the Java test can step
     * aside, and it reads a property only the {@code ui-tests} profile sets. That makes the profile the
     * only place the browser claim is turned on, so deleting the property would turn the gate green
     * without asking Chrome anything. This reads the wiring itself, not a run of it.
     */
    @Test
    void theFrontendGateRunsTheBrowserTestInsteadOfLettingItSkip() {
        Path root = repositoryRoot();
        Element project = parse(root.resolve("next-access-gateway").resolve("pom.xml"));
        Element uiTests = profiles(project).stream()
                .filter(profile -> "ui-tests".equals(text(firstChild(profile, "id"))))
                .findFirst()
                .orElse(null);
        assertTrue(uiTests != null, "next-access-gateway has no ui-tests profile; the browser gate has no switch");
        Element build = firstChild(uiTests, "build");
        Element plugin = build == null ? null : surefireIn(firstChild(build, "plugins"));
        assertTrue(
                plugin != null,
                "the ui-tests profile does not configure surefire, so it cannot turn the" + " browser case on");
        Element configuration = firstChild(plugin, "configuration");
        Element variables = configuration == null ? null : firstChild(configuration, "systemPropertyVariables");
        Element flag = variables == null ? null : firstChild(variables, "lightningpom.ui.e2e");
        assertEquals(
                "true",
                flag == null ? null : flag.getTextContent().trim(),
                "the ui-tests profile no longer sets lightningpom.ui.e2e=true; UiE2eGateTest would skip and the"
                        + " console gate would go green without a browser");
        assertTrue(
                Files.isRegularFile(root.resolve("ui").resolve("e2e").resolve("console.e2e.mjs")),
                "the ui-tests profile names a browser case that is no longer in the tree");
    }

    @Test
    void theScanReachesEveryModuleAndTheWholeSet() {
        Analysis analysis = analyse();
        Gate standalone = analysis.gates().getFirst();
        Gate cluster = analysis.gates().get(1);
        long inStandalone = analysis.candidates().stream()
                .filter(source -> standalone.modules().contains(source.module()))
                .filter(source -> selected(source, standalone.executions(), analysis.tagsOf(source)))
                .count();
        long inCluster = analysis.candidates().stream()
                .filter(source -> cluster.modules().contains(source.module()))
                .filter(source -> selected(source, cluster.executions(), analysis.tagsOf(source)))
                .count();
        long inBoth = analysis.candidates().stream()
                .filter(source -> standalone.modules().contains(source.module()))
                .filter(source -> selected(source, standalone.executions(), analysis.tagsOf(source)))
                .filter(source -> cluster.modules().contains(source.module()))
                .filter(source -> selected(source, cluster.executions(), analysis.tagsOf(source)))
                .count();
        long uncovered = analysis.candidates().size() - (inStandalone + inCluster - inBoth);
        Set<String> modules = new TreeSet<>();
        analysis.candidates().forEach(source -> modules.add(source.module()));
        System.out.println("[coverage] files=" + analysis.testTree().size() + " shaped="
                + analysis.shaped() + " classes=" + analysis.candidates().size() + " modules=" + modules.size()
                + " standalone=" + inStandalone + " cluster=" + inCluster + " both=" + inBoth
                + " uncovered=" + uncovered + " tags=" + analysis.knownTags());

        assertTrue(
                analysis.testTree().size() >= 140,
                "the walk found " + analysis.testTree().size() + " test sources, below the broken-ruler floor of 140");
        assertTrue(
                analysis.shaped() >= 140,
                "only " + analysis.shaped() + " files are named like tests," + " below the broken-ruler floor of 140");
        assertTrue(
                analysis.candidates().size() >= 140,
                "only " + analysis.candidates().size()
                        + " classes declare or inherit a test, below the broken-ruler floor of 140");
        assertTrue(
                modules.size() >= 8,
                "the walk reached only " + modules + " - the test sources are spread across more modules than that");
        assertTrue(
                inStandalone >= 120,
                "the standalone gate selects only " + inStandalone
                        + " classes, below the floor of 120 - the reader, not the tree, is wrong");
        assertTrue(
                inCluster >= 110,
                "the cluster gate selects only " + inCluster
                        + " classes, below the floor of 110 - the reader, not the tree, is wrong");
        assertTrue(
                inBoth >= 100,
                "only " + inBoth + " classes are selected by both full gates, below the"
                        + " floor of 100 - the profile reader is not reaching the modules");
    }

    private static boolean selected(Source source, Map<String, List<Execution>> executions, Set<String> tags) {
        List<Execution> moduleExecutions = executions.get(source.module());
        if (moduleExecutions == null) {
            return false;
        }
        return moduleExecutions.stream()
                .anyMatch(execution -> execution.selection().selects(source.relativePath(), tags));
    }

    private static Analysis analyse() {
        Path root = repositoryRoot();
        Scan scan = scanSources(root);
        Map<String, List<Source>> byName = new TreeMap<>();
        for (Source source : scan.sources()) {
            byName.computeIfAbsent(source.className(), _ -> new ArrayList<>()).add(source);
        }
        List<Source> testTree = scan.sources().stream().filter(Source::testTree).toList();
        List<Source> candidates = new ArrayList<>();
        List<String> missing = new ArrayList<>(scan.unparsedTestShaped());
        int shaped = 0;
        for (Source source : testTree) {
            boolean shapedName = testShaped(source.fileName());
            if (shapedName) {
                shaped++;
            }
            boolean inheritsATest = hasTests(source, byName, new LinkedHashSet<>());
            if (source.abstractClass()) {
                if (shapedName) {
                    missing.add(source.module() + "/" + source.fileName()
                            + " is abstract and named like a test; surefire skips it silently");
                }
                continue;
            }
            if (source.directTest() || source.archTest() || (shapedName && inheritsATest)) {
                candidates.add(source);
            } else if (shapedName) {
                missing.add(source.module() + "/" + source.fileName()
                        + " is named like a test but declares no test and inherits none");
            }
        }
        Map<String, Set<String>> tagsByFile = new TreeMap<>();
        for (Source source : testTree) {
            tagsByFile.put(source.module() + "/" + source.fileName(), effectiveTags(source, byName));
        }
        List<String> unsupportedGroups = new ArrayList<>();
        Gate standalone = gate("standalone", false, root, unsupportedGroups);
        Gate cluster = gate("cluster", true, root, unsupportedGroups);
        List<Gate> gates = List.of(standalone, cluster);
        return new Analysis(
                testTree,
                candidates,
                missing,
                shaped,
                gates,
                knownTags(gates),
                unsupportedGroups,
                pomsThatTurnTestsOff(root),
                tagsByFile);
    }

    private static boolean hasTests(Source source, Map<String, List<Source>> byName, Set<String> path) {
        if (source.directTest() || source.archTest()) {
            return true;
        }
        String base = baseName(source.extendsName());
        if (base == null || !path.add(base)) {
            return false;
        }
        try {
            Source parent = resolve(base, source.module(), byName);
            return parent != null && parent != source && hasTests(parent, byName, path);
        } finally {
            path.remove(base);
        }
    }

    private static Set<String> effectiveTags(Source source, Map<String, List<Source>> byName) {
        Set<String> tags = new TreeSet<>(source.tags());
        Set<String> visited = new LinkedHashSet<>();
        Source current = source;
        while (true) {
            String base = baseName(current.extendsName());
            if (base == null || !visited.add(base)) {
                return tags;
            }
            Source parent = resolve(base, current.module(), byName);
            if (parent == null) {
                return tags;
            }
            tags.addAll(parent.tags());
            current = parent;
        }
    }

    private static Source resolve(String simpleName, String module, Map<String, List<Source>> byName) {
        List<Source> matches = byName.getOrDefault(simpleName, List.of());
        return matches.stream()
                .filter(source -> source.module().equals(module))
                .findFirst()
                .orElse(matches.isEmpty() ? null : matches.getFirst());
    }

    private static String baseName(String extendsName) {
        if (extendsName == null) {
            return null;
        }
        int dot = extendsName.lastIndexOf('.');
        return dot < 0 ? extendsName : extendsName.substring(dot + 1);
    }

    private static Gate gate(String name, boolean explicitProfile, Path root, List<String> unsupportedGroups) {
        Element project = parse(root.resolve("pom.xml"));
        Set<String> modules = new TreeSet<>();
        readModules(firstChild(project, "modules"), modules);
        for (Element profile : appliedProfiles(project, name, explicitProfile)) {
            readModules(firstChild(profile, "modules"), modules);
        }
        // The two plugins are declared separately and a module may configure either: surefire inherits
        // its configuration through pluginManagement, while the root declares failsafe's includes in
        // build/plugins. Reading them as one list is what makes a failsafe-only class count as covered.
        Selection surefire = pluginSpec(surefireInManagement(project)).selection();
        Selection failsafe = pluginSpec(failsafeIn(buildPlugins(project))).selection();
        Map<String, List<Execution>> executionsByModule = new TreeMap<>();
        for (String module : modules) {
            List<Execution> executions = new ArrayList<>();
            executions.addAll(moduleExecutions(
                    root,
                    module,
                    name,
                    explicitProfile,
                    surefire,
                    TestClassCoverageInventoryTest::surefireIn,
                    unsupportedGroups));
            executions.addAll(moduleExecutions(
                    root,
                    module,
                    name,
                    explicitProfile,
                    failsafe,
                    TestClassCoverageInventoryTest::failsafeIn,
                    unsupportedGroups));
            executionsByModule.put(module, executions);
        }
        return new Gate(name, modules, executionsByModule);
    }

    private static List<Execution> moduleExecutions(
            Path root,
            String module,
            String gateName,
            boolean explicitProfile,
            Selection inherited,
            Function<Element, Element> pluginIn,
            List<String> unsupportedGroups) {
        Path pom = root.resolve(module).resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return List.of(new Execution("default-test", inherited));
        }
        Element project = parse(pom);
        Element build = firstChild(project, "build");
        PluginSpec base = pluginSpec(build == null ? null : pluginIn.apply(firstChild(build, "plugins")));
        Selection selection = inherited.overlay(base.selection());
        Map<String, Selection> rawExecutions = new LinkedHashMap<>(base.executions());
        for (Element profile : appliedProfiles(project, gateName, explicitProfile)) {
            Element profileBuild = firstChild(profile, "build");
            PluginSpec profileSpec =
                    pluginSpec(profileBuild == null ? null : pluginIn.apply(firstChild(profileBuild, "plugins")));
            selection = selection.overlay(profileSpec.selection());
            rawExecutions.putAll(profileSpec.executions());
        }
        checkGroups(selection, module + " (" + gateName + ")", unsupportedGroups);
        List<Execution> executions = new ArrayList<>();
        if (rawExecutions.isEmpty()) {
            executions.add(new Execution("default-test", selection));
        } else {
            Selection pluginSelection = selection;
            rawExecutions.forEach((id, executionSelection) -> {
                Selection merged = pluginSelection.overlay(executionSelection);
                checkGroups(merged, module + " (" + gateName + ", " + id + ")", unsupportedGroups);
                executions.add(new Execution(id, merged));
            });
        }
        return executions;
    }

    private static Set<String> knownTags(List<Gate> gates) {
        Set<String> tags = new TreeSet<>();
        for (Gate gate : gates) {
            for (List<Execution> executions : gate.executions().values()) {
                for (Execution execution : executions) {
                    if (execution.selection().excludedGroups() != null) {
                        tags.addAll(execution.selection().excludedGroups());
                    }
                    if (execution.selection().includedGroups() != null) {
                        tags.addAll(execution.selection().includedGroups());
                    }
                }
            }
        }
        return tags;
    }

    private static void checkGroups(Selection selection, String where, List<String> unsupported) {
        checkGroups(selection.excludedGroups(), where, unsupported);
        checkGroups(selection.includedGroups(), where, unsupported);
    }

    private static void checkGroups(Set<String> groups, String where, List<String> unsupported) {
        if (groups == null) {
            return;
        }
        for (String group : groups) {
            if (!GROUP_TOKEN.matcher(group).matches()) {
                unsupported.add(where + " names a group expression this account cannot read: " + group);
            }
        }
    }

    private static List<String> pomsThatTurnTestsOff(Path root) {
        List<String> found = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                Path pom = module.resolve("pom.xml");
                if (!Files.isRegularFile(pom)) {
                    continue;
                }
                String text = XML_COMMENT.matcher(read(pom)).replaceAll("");
                if (text.contains("<skipTests>true</skipTests>")
                        || text.contains("<maven.test.skip>true</maven.test.skip>")
                        || text.contains("<maven.test.skip.exec>true</maven.test.skip.exec>")) {
                    found.add(module.getFileName().toString());
                }
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot list modules under " + root, unreadable);
        }
        return found;
    }

    private static List<Element> appliedProfiles(Element project, String gateName, boolean explicitProfile) {
        List<Element> profiles = profiles(project);
        boolean hasGateProfile =
                profiles.stream().anyMatch(profile -> gateName.equals(text(firstChild(profile, "id"))));
        if (explicitProfile && hasGateProfile) {
            return profiles.stream()
                    .filter(profile -> gateName.equals(text(firstChild(profile, "id"))))
                    .toList();
        }
        return profiles.stream()
                .filter(TestClassCoverageInventoryTest::activeByDefault)
                .toList();
    }

    private static List<Element> profiles(Element project) {
        Element profiles = firstChild(project, "profiles");
        return profiles == null ? List.of() : children(profiles, "profile");
    }

    private static boolean activeByDefault(Element profile) {
        Element activation = firstChild(profile, "activation");
        Element active = activation == null ? null : firstChild(activation, "activeByDefault");
        return active != null && "true".equals(active.getTextContent().trim());
    }

    private static void readModules(Element modules, Set<String> into) {
        if (modules == null) {
            return;
        }
        for (Element module : children(modules, "module")) {
            into.add(module.getTextContent().trim());
        }
    }

    private static Element surefireInManagement(Element project) {
        Element build = firstChild(project, "build");
        Element management = build == null ? null : firstChild(build, "pluginManagement");
        return management == null ? null : surefireIn(firstChild(management, "plugins"));
    }

    private static Element buildPlugins(Element project) {
        Element build = firstChild(project, "build");
        return build == null ? null : firstChild(build, "plugins");
    }

    private static Element failsafeIn(Element plugins) {
        if (plugins == null) {
            return null;
        }
        for (Element plugin : children(plugins, "plugin")) {
            Element artifactId = firstChild(plugin, "artifactId");
            if (artifactId != null
                    && "maven-failsafe-plugin"
                            .equals(artifactId.getTextContent().trim())) {
                return plugin;
            }
        }
        return null;
    }

    private static Element surefireIn(Element plugins) {
        if (plugins == null) {
            return null;
        }
        for (Element plugin : children(plugins, "plugin")) {
            Element artifactId = firstChild(plugin, "artifactId");
            if (artifactId != null
                    && "maven-surefire-plugin"
                            .equals(artifactId.getTextContent().trim())) {
                return plugin;
            }
        }
        return null;
    }

    private static PluginSpec pluginSpec(Element plugin) {
        if (plugin == null) {
            return new PluginSpec(Selection.EMPTY, Map.of());
        }
        Selection selection = readSelection(firstChild(plugin, "configuration"));
        Map<String, Selection> executions = new LinkedHashMap<>();
        Element executionsElement = firstChild(plugin, "executions");
        if (executionsElement != null) {
            for (Element execution : children(executionsElement, "execution")) {
                String id = text(firstChild(execution, "id"));
                if (id == null || id.isBlank()) {
                    id = "default-test";
                }
                executions.put(id, readSelection(firstChild(execution, "configuration")));
            }
        }
        return new PluginSpec(selection, executions);
    }

    private static Selection readSelection(Element configuration) {
        if (configuration == null) {
            return Selection.EMPTY;
        }
        return new Selection(
                readPatterns(configuration, "includes", "include"),
                readPatterns(configuration, "excludes", "exclude"),
                readGroups(firstChild(configuration, "excludedGroups")),
                readGroups(firstChild(configuration, "groups")));
    }

    private static List<String> readPatterns(Element configuration, String container, String item) {
        Element element = firstChild(configuration, container);
        if (element == null) {
            return null;
        }
        List<String> patterns = new ArrayList<>();
        for (Element child : children(element, item)) {
            String value = child.getTextContent().trim();
            if (!value.isEmpty()) {
                patterns.add(value);
            }
        }
        return patterns;
    }

    private static Set<String> readGroups(Element element) {
        if (element == null) {
            return null;
        }
        Set<String> groups = new LinkedHashSet<>();
        for (String token : element.getTextContent().split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                groups.add(trimmed);
            }
        }
        return groups;
    }

    static boolean matches(String relativePath, String pattern) {
        // Surefire's patterns are paths, not file names: `**/exec/*Test.java` names a package, and matching
        // only the bare name made such a pattern never match - for an exclude that reads as "covered" while
        // surefire skips the class. `**/` spans zero or more directories, `*` stays inside one segment.
        String glob = pattern.trim().replace('\\', '/');
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                if (i + 2 < glob.length() && glob.charAt(i + 2) == '/') {
                    regex.append("(?:.*/)?");
                    i += 2;
                } else {
                    regex.append(".*");
                    i += 1;
                }
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return relativePath.replace('\\', '/').matches(regex.toString());
    }

    private static boolean testShaped(String fileName) {
        if (!fileName.endsWith(".java")) {
            return false;
        }
        String stem = fileName.substring(0, fileName.length() - 5);
        return stem.startsWith("Test") || stem.endsWith("Test") || stem.endsWith("Tests") || stem.endsWith("TestCase");
    }

    private static Scan scanSources(Path root) {
        List<Source> sources = new ArrayList<>();
        List<String> unparsed = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                String name = module.getFileName().toString();
                collect(module.resolve("src").resolve("test").resolve("java"), name, true, sources, unparsed);
                collect(module.resolve("src").resolve("main").resolve("java"), name, false, sources, unparsed);
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot walk modules under " + root, unreadable);
        }
        return new Scan(sources, unparsed);
    }

    private static void collect(
            Path directory, String module, boolean testTree, List<Source> sources, List<String> unparsed) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.filter(candidate -> candidate.toString().endsWith(".java"))
                    .sorted()
                    .toList()) {
                Source source =
                        readSource(module, path, directory.relativize(path).toString(), testTree);
                if (source != null) {
                    sources.add(source);
                } else if (testTree && testShaped(path.getFileName().toString())) {
                    unparsed.add(module + "/" + path.getFileName());
                }
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot walk " + directory, unreadable);
        }
    }

    static Source readSource(String module, Path path, String relativePath, boolean testTree) {
        String raw = read(path);
        String noStrings = scan(raw, false);
        String code = scan(raw, true);
        List<int[]> spans = new ArrayList<>();
        List<String> names = new ArrayList<>();
        Matcher declaration = CLASS_DECLARATION.matcher(noStrings);
        while (declaration.find()) {
            int bodyStart = noStrings.indexOf('{', declaration.end());
            if (bodyStart < 0) {
                continue;
            }
            int depth = 0;
            int bodyEnd = bodyStart;
            for (int i = bodyStart; i < noStrings.length(); i++) {
                char c = noStrings.charAt(i);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        bodyEnd = i;
                        break;
                    }
                }
            }
            spans.add(new int[] {declaration.start(), bodyStart, bodyEnd});
            names.add(declaration.group(1));
        }
        if (spans.isEmpty()) {
            return null;
        }

        // One model per declaration, each with its own annotation header and its own body. A whole-file
        // "does @Test appear anywhere" cannot tell a nested class JUnit never discovers from the test class
        // itself, which is how a file whose only @Test sits in a non-@Nested inner class passed both
        // directions while surefire ran nothing in it.
        boolean directTest = false;
        boolean archTest = false;
        Set<String> tags = new TreeSet<>();
        for (int i = 0; i < spans.size(); i++) {
            int[] span = spans.get(i);
            // The annotation block starts at the nearest preceding class-body boundary, not at the nearest
            // brace: an annotation may carry braces of its own (@SpringBootTest(properties = {...})), and
            // cutting there would drop the @Tag written before it.
            int headerStart = 0;
            for (int[] other : spans) {
                if (other[1] < span[0]) {
                    headerStart = Math.max(headerStart, other[1]);
                }
                if (other[2] < span[0]) {
                    headerStart = Math.max(headerStart, other[2]);
                }
            }
            String header = code.substring(headerStart, span[0]);
            StringBuilder own = new StringBuilder(code.substring(span[1], span[2] + 1));
            for (int j = 0; j < spans.size(); j++) {
                if (j != i && spans.get(j)[1] > span[1] && spans.get(j)[2] <= span[2]) {
                    for (int k = spans.get(j)[1] - span[1]; k <= spans.get(j)[2] - span[1]; k++) {
                        own.setCharAt(k, ' ');
                    }
                }
            }
            String body = own.toString();
            // JUnit discovers the outer class and @Nested inner classes; anything else is a helper.
            boolean discovered = i == 0 || header.contains("@Nested");
            if (!discovered) {
                continue;
            }
            directTest |= TEST_ANNOTATION.matcher(body).find();
            archTest |= ARCH_TEST.matcher(body).find();
            Matcher tag = TAG.matcher(header);
            while (tag.find()) {
                tags.add(tag.group(1));
            }
            Matcher methodTag = TAG.matcher(body);
            while (methodTag.find()) {
                tags.add(methodTag.group(1));
            }
        }

        int[] outer = spans.getFirst();
        String outerDeclaration = noStrings.substring(outer[0], outer[1]);
        boolean abstractClass = Pattern.compile("\\babstract\\s+class\\b")
                .matcher(outerDeclaration)
                .find();
        String extendsName = null;
        Matcher inheritance = Pattern.compile(
                        "class\\s+" + Pattern.quote(names.getFirst()) + "\\s+extends\\s+([\\w.]+)")
                .matcher(code);
        if (inheritance.find()) {
            extendsName = inheritance.group(1);
        }
        return new Source(
                module,
                path,
                path.getFileName().toString(),
                relativePath,
                names.getFirst(),
                abstractClass,
                directTest,
                archTest,
                tags,
                extendsName,
                testTree);
    }

    private static String scan(String source, boolean keepStrings) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < source.length()
                        && !(source.charAt(i) == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/')) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < source.length()) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' && source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                end = end < 0 ? source.length() : end + 3;
                // A text block is data, never an annotation, so it is blanked in both modes: keeping it would
                // let a fixture that quotes @Tag or @Test inside a block declare tags and tests of its own.
                appendSegment(out, source, i, end, false);
                i = end;
            } else if (c == '"' || c == '\'') {
                int start = i;
                char quote = c;
                i++;
                while (i < source.length()) {
                    char next = source.charAt(i);
                    if (next == '\\') {
                        i += 2;
                        continue;
                    }
                    i++;
                    if (next == quote) {
                        break;
                    }
                }
                appendSegment(out, source, start, Math.min(i, source.length()), keepStrings);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void appendSegment(StringBuilder out, String source, int start, int end, boolean keep) {
        if (keep) {
            out.append(source, start, end);
            return;
        }
        for (int i = start; i < end; i++) {
            out.append(source.charAt(i) == '\n' ? '\n' : ' ');
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException unreadable) {
            throw new UncheckedIOException("cannot read " + path, unreadable);
        }
    }

    private static Path repositoryRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return root;
    }

    private static Element parse(Path pom) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException unreadable) {
            throw new IllegalStateException("cannot read " + pom, unreadable);
        }
    }

    private static Element firstChild(Element parent, String name) {
        if (parent == null) {
            return null;
        }
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                return element;
            }
        }
        return null;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        if (parent == null) {
            return found;
        }
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getTagName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static String text(Element element) {
        return element == null ? null : element.getTextContent().trim();
    }

    record Source(
            String module,
            Path path,
            String fileName,
            String relativePath,
            String className,
            boolean abstractClass,
            boolean directTest,
            boolean archTest,
            Set<String> tags,
            String extendsName,
            boolean testTree) {}

    private record Scan(List<Source> sources, List<String> unparsedTestShaped) {}

    private record Analysis(
            List<Source> testTree,
            List<Source> candidates,
            List<String> missingTests,
            int shaped,
            List<Gate> gates,
            Set<String> knownTags,
            List<String> unsupportedGroups,
            List<String> skippedPoms,
            Map<String, Set<String>> tagsByFile) {

        Set<String> tagsOf(Source source) {
            return tagsByFile.getOrDefault(source.module() + "/" + source.fileName(), Set.of());
        }
    }

    private record Gate(String name, Set<String> modules, Map<String, List<Execution>> executions) {}

    private record Execution(String id, Selection selection) {}

    private record PluginSpec(Selection selection, Map<String, Selection> executions) {}

    private record Selection(
            List<String> includes, List<String> excludes, Set<String> excludedGroups, Set<String> includedGroups) {

        static final Selection EMPTY = new Selection(null, null, null, null);

        Selection overlay(Selection override) {
            return new Selection(
                    override.includes != null ? override.includes : includes,
                    override.excludes != null ? override.excludes : excludes,
                    override.excludedGroups != null ? override.excludedGroups : excludedGroups,
                    override.includedGroups != null ? override.includedGroups : includedGroups);
        }

        boolean selects(String relativePath, Set<String> tags) {
            List<String> useIncludes = includes == null || includes.isEmpty() ? DEFAULT_INCLUDES : includes;
            if (useIncludes.stream().noneMatch(pattern -> matches(relativePath, pattern))) {
                return false;
            }
            if (excludes != null && excludes.stream().anyMatch(pattern -> matches(relativePath, pattern))) {
                return false;
            }
            if (excludedGroups != null && !Collections.disjoint(tags, excludedGroups)) {
                return false;
            }
            return includedGroups == null || includedGroups.isEmpty() || !Collections.disjoint(tags, includedGroups);
        }
    }
}
