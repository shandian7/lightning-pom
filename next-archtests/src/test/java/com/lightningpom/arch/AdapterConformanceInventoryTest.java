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

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The conformance suites are how this project makes "a port has two real adapters that behave the same" a
 * checked claim instead of a sentence in a design document. That sentence is only as strong as the pairing
 * between suite and adapter, and nothing was checking the pairing: a suite nobody runs, or a third adapter
 * added beside two tested ones, leaves every existing test green while the promise quietly describes fewer
 * implementations than it claims to.
 *
 * <p>Both halves are read from bytecode. Which port a suite inspects is the return type of its abstract
 * factory method, which adapters exist is production inheritance, and which adapter a run actually exercises
 * is the constructor call inside the class that extends the suite. Suites are read from this module's
 * compile classpath; the runs are read from the compiled test classes of the modules that were built before
 * this one, because a run lives in the module that owns the adapter.
 */
class AdapterConformanceInventoryTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    private static final String TCK_PACKAGE = "com.lightningpom.tck";
    private static final String CORE_PACKAGE = "com.lightningpom.core";

    /**
     * Adapters deliberately not held to their port's suite, with the reason. Empty today, and asserted to
     * stay explainable rather than silent: see {@code nothingIsRegisteredAsHeldElsewhereBecauseEverythingIsHeld}.
     */
    private static final Map<String, String> HELD_ELSEWHERE = Map.of();

    /** Floors for the instrument, not for the adapters: a scan that saw nothing would pass every claim above. */
    private static final int SUITES_FLOOR = 2;

    private static final int PORTS_FLOOR = 2;
    private static final int ADAPTERS_FLOOR = 4;
    private static final int RUNS_FLOOR = 6;
    private static final int TEST_DIRS_FLOOR = 3;

    @Test
    void everyConformanceSuiteIsRunAgainstAtLeastOneAdapter() {
        List<String> unrun = new ArrayList<>();
        for (JavaClass suite : suites().keySet()) {
            if (runsOf(suite).isEmpty()) {
                unrun.add(suite.getSimpleName());
            }
        }
        assertTrue(
                unrun.isEmpty(),
                "these conformance suites exist and are run by nothing: " + unrun
                        + " - a suite nobody extends promises conformance it never measures, which is the shape this"
                        + " project calls a decoration");
    }

    @Test
    void everyAdapterOfAnInspectedPortIsHeldToThatPortSuite() {
        List<String> unheld = new ArrayList<>();
        for (Map.Entry<JavaClass, String> suite : suites().entrySet()) {
            String port = suite.getValue();
            for (JavaClass adapter : adapters(port)) {
                if (!isHeldTo(suite.getKey(), adapter) && !HELD_ELSEWHERE.containsKey(adapter.getSimpleName())) {
                    unheld.add(adapter.getSimpleName() + " implements " + port + " but no class extending "
                            + suite.getKey().getSimpleName() + " constructs it");
                }
            }
        }
        assertTrue(
                unheld.isEmpty(),
                "these adapters are production implementations of a port that has a"
                        + " conformance suite, yet no suite run ever exercises them, so an operator switching delivery"
                        + " or wiring the new type gets behaviour the suite never promised: " + unheld
                        + "\neither add the run in the module that owns the adapter, or register the type here with the"
                        + " sentence saying what holds it instead");
    }

    @Test
    void nothingIsRegisteredAsHeldElsewhereBecauseEverythingIsHeld() {
        List<String> nowHeld = new ArrayList<>();
        for (String registered : HELD_ELSEWHERE.keySet()) {
            for (Map.Entry<JavaClass, String> suite : suites().entrySet()) {
                for (JavaClass adapter : adapters(suite.getValue())) {
                    if (adapter.getSimpleName().equals(registered) && isHeldTo(suite.getKey(), adapter)) {
                        nowHeld.add(registered);
                    }
                }
            }
        }
        assertTrue(
                nowHeld.isEmpty(),
                "these adapters are registered as not held to their suite, but a run"
                        + " constructs them now, so the reason beside the entry is stale: " + nowHeld);
        assertTrue(
                HELD_ELSEWHERE.isEmpty(),
                "this inventory was built while every adapter was held to its"
                        + " suite, and " + HELD_ELSEWHERE.size() + " entries are now registered - the assertions above"
                        + " would be reading a list instead of a check, so re-measure what each entry replaces before"
                        + " leaving it here");
    }

    @Test
    void theScanSeesTheWholeConformanceSurface() {
        Map<JavaClass, String> found = suites();
        Set<String> ports = new LinkedHashSet<>(found.values());
        int adapters = 0;
        int runs = 0;
        for (String port : ports) {
            adapters += adapters(port).size();
        }
        for (JavaClass suite : found.keySet()) {
            runs += runsOf(suite).size();
        }
        List<Path> runDirs = builtDirs("test-classes");
        List<Path> suiteDirs = builtDirs("classes");
        System.out.println("[tck] suites=" + found.size() + " ports=" + ports.size() + " adapters=" + adapters
                + " runs=" + runs + " registeredUnheld=" + HELD_ELSEWHERE.size() + " testDirs=" + runDirs.size()
                + " classDirs=" + suiteDirs.size());

        assertTrue(
                found.size() >= SUITES_FLOOR,
                "the scan found " + found.size() + " conformance suites, below"
                        + " the floor of " + SUITES_FLOOR + " - the suite package is not being read, so every claim"
                        + " above would compare against an empty list");
        assertTrue(
                ports.size() >= PORTS_FLOOR,
                "the suites name " + ports.size() + " ports, below the floor of " + PORTS_FLOOR
                        + " - the abstract factory methods are no longer being read");
        assertTrue(
                adapters >= ADAPTERS_FLOOR,
                "the scan found " + adapters + " adapters of those ports, below"
                        + " the floor of " + ADAPTERS_FLOOR + " - production implementations are being missed, which is"
                        + " exactly how a new adapter would slip past this file unnoticed");
        assertTrue(
                runs >= RUNS_FLOOR,
                "the scan found " + runs + " suite runs in compiled test classes, below"
                        + " the floor of " + RUNS_FLOOR + " - the compiled tests of the adapter modules are not on this"
                        + " walk, so run a full build (mvn verify) rather than trusting these readings");
        assertTrue(
                runDirs.size() >= TEST_DIRS_FLOOR,
                "the walk found " + runDirs.size() + " built test-classes"
                        + " directories under the repository root, below the floor of " + TEST_DIRS_FLOOR
                        + " - this module is being run before its neighbours were built");
        assertTrue(
                suiteDirs.size() >= TEST_DIRS_FLOOR,
                "the walk found " + suiteDirs.size() + " built classes"
                        + " directories, below the floor of " + TEST_DIRS_FLOOR + " - the suite classes themselves are"
                        + " not readable, so the scan would report zero suites for the wrong reason");
    }

    /** suite class -> the port it inspects, taken from the return type of its abstract factory method. */
    private Map<JavaClass, String> suites() {
        Map<JavaClass, String> out = new LinkedHashMap<>();
        for (JavaClass clazz : built()) {
            if (!isTckPackage(clazz.getPackageName()) || !clazz.getModifiers().contains(JavaModifier.ABSTRACT)) {
                continue;
            }
            for (JavaMethod method : clazz.getMethods()) {
                if (!method.getModifiers().contains(JavaModifier.ABSTRACT)) {
                    continue;
                }
                String returned = method.getReturnType().getName();
                if (isCorePortPackage(returned) && isInterface(returned)) {
                    out.put(clazz, returned);
                }
            }
        }
        return out;
    }

    /** TCK suites moved with their domains after the split: each lives in its owner's {@code tck} package. */
    private static boolean isTckPackage(String pkg) {
        return pkg.equals(TCK_PACKAGE) || pkg.endsWith(".tck");
    }

    /** Ports now live under core packages too (the shared kernel and each service's own {@code *.core.*}). */
    private static boolean isCorePortPackage(String name) {
        return name.startsWith(CORE_PACKAGE + ".") || name.contains(".core.");
    }

    private boolean isInterface(String typeName) {
        for (JavaClass clazz : PRODUCTION) {
            if (clazz.getName().equals(typeName)) {
                return clazz.isInterface();
            }
        }
        return false;
    }

    /** Production implementations of one port. */
    private Set<JavaClass> adapters(String port) {
        Set<JavaClass> out = new LinkedHashSet<>();
        for (JavaClass clazz : PRODUCTION) {
            if (clazz.isInterface() || clazz.getName().equals(port) || isTckPackage(clazz.getPackageName())) {
                continue;
            }
            if (clazz.getPackageName().startsWith("com.lightningpom") && clazz.isAssignableTo(port)) {
                out.add(clazz);
            }
        }
        return out;
    }

    private Set<JavaClass> runsOf(JavaClass suite) {
        Set<JavaClass> out = new LinkedHashSet<>();
        for (JavaClass clazz : built()) {
            if (clazz.isAssignableTo(suite.getName()) && !clazz.getName().equals(suite.getName())) {
                out.add(clazz);
            }
        }
        return out;
    }

    private boolean isHeldTo(JavaClass suite, JavaClass adapter) {
        for (JavaClass run : runsOf(suite)) {
            for (JavaConstructorCall call : run.getConstructorCallsFromSelf()) {
                if (adapter.getName().equals(call.getTargetOwner().getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private JavaClasses built() {
        return BUILT;
    }

    /**
     * Compiled output read from the build directory rather than from this module's classpath, on purpose.
     *
     * <p>A suite run lives in the test bytecode of the module that owns the adapter, which no classpath of
     * this module will ever carry. And the suite classes themselves stay off the classpath here because
     * adding {@code next-core-tck} as a dependency of this module was measured to be a real change to the
     * architecture statement: {@code ArchitectureTest.layers} fails with "Class
     * com.lightningpom.identity.tck.LoginThrottleTck is not contained in architecture", since that rule was
     * tightened to require every imported class to belong to a layer. Redesigning the layer list to accommodate one
     * inventory would be that rule telling a test file how the product is organised, which is backwards.
     */
    private static final JavaClasses BUILT = new ClassFileImporter().importPaths(builtDirs("classes", "test-classes"));

    /**
     * Every {@code <module>/target/<kind>} directory under the repository root - the suites are read from
     * {@code classes}, the runs from {@code test-classes}. Maven runs a module's tests with that module as the
     * working directory, so both the module directory and its parent are tried; whichever one holds sibling
     * modules wins, and neither winning means the neighbours were never built, which is what the floors report.
     */
    private static List<Path> builtDirs(String... kinds) {
        List<Path> dirs = new ArrayList<>();
        for (Path root : candidateRoots()) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var children = Files.list(root)) {
                children.forEach(module -> {
                    for (String kind : kinds) {
                        Path built = module.resolve("target").resolve(kind);
                        if (Files.isDirectory(built)) {
                            dirs.add(built);
                        }
                    }
                });
            } catch (IOException unreadable) {
                throw new UncheckedIOException("cannot walk " + root, unreadable);
            }
            if (!dirs.isEmpty()) {
                break;
            }
        }
        return new ArrayList<>(new TreeSet<>(dirs));
    }

    private static List<Path> candidateRoots() {
        List<Path> out = new ArrayList<>();
        Path here = Path.of(System.getProperty("user.dir"));
        out.add(here);
        Path parent = here.getParent();
        if (parent != null) {
            out.add(parent);
        }
        return out;
    }
}
