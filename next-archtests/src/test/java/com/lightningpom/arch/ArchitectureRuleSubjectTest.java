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

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.library.dependencies.Slice;
import com.tngtech.archunit.library.dependencies.Slices;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Every rule in {@link ArchitectureTest} is an implication, and an implication with nothing on its left side
 * passes forever.
 *
 * <p>That is the failure mode this checks: a package rename or a module drop does not break any architecture
 * test, it just shrinks what they look at until they assert nothing at all. The handoff quotes a rule count as
 * a guarantee, so the count is worth checking against the classes that actually exist.
 *
 * <p>The rules live in {@link ArchitectureTest} and in {@link PackageBoundaryArchitectureTest} - the second
 * class holds the package edges inside the control plane and the core subpackage cycle rule; both are listed
 * here because a rule with an empty subject set is silent in either file.
 *
 * <p>Each entry names a rule and counts the classes its subject set matches today. A zero means the rule is
 * guarding nothing, and the only honest way to keep one is to say here why it is kept anyway —
 * {@code alibaba_stays_inside_the_cloud_module}'s <em>exemption</em> is exactly that case: the rule itself is
 * live (its subject set is "everything else"), but the package it carves out has no classes yet, so today the
 * carve-out is decoration.
 */
class ArchitectureRuleSubjectTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    @Test
    void everyRuleHasClassesToLookAt() {
        Map<String, Integer> subjects = new LinkedHashMap<>();
        subjects.put("protocol_is_jdk_only", count("com.lightningpom.protocol.."));
        subjects.put("agent_stays_out_of_the_web_stack", count("com.lightningpom.agent.."));
        subjects.put("agent_file_bytes_only_move_through_the_admission_point", count("com.lightningpom.agent.."));
        subjects.put("control_plane_never_reaches_into_the_runner", count("com.lightningpom.controlplane.."));
        subjects.put("core_does_not_depend_on_adapters_or_applications", count("com.lightningpom.core.."));
        subjects.put("no_service_locator", CLASSES.size());
        subjects.put("controllers_do_not_touch_persistence", count("..controlplane.controller.."));
        subjects.put("controllers_live_in_the_control_plane", countControllers());
        subjects.put("uploads_are_streamed_not_buffered", count("..controlplane.controller.."));
        subjects.put("operator_use_cases_name_their_caller", (int) CLASSES.stream()
                .filter(c -> c.getPackageName().equals("com.lightningpom.core.usecase")
                        || c.getPackageName().endsWith(".core.usecase"))
                .count());
        subjects.put("security_never_depends_on_controllers", count("..controlplane.security.."));
        subjects.put("controllers_never_depend_on_the_session_package", count("..controlplane.controller.."));
        subjects.put("the_session_package_never_depends_on_controllers", count("..controlplane.session.."));
        subjects.put("assets_do_not_reach_the_peer_web_modules", count("com.lightningpom.asset.controlplane.asset.."));
        // Both cycles rules' slice patterns are measured class by class below (one method each) — a count here
        // would only repeat the measurement that can actually catch a pattern that stopped matching.
        subjects.put("no_cycles_between_top_level_modules", count("com.lightningpom.."));
        subjects.put("no_cycles_between_core_subpackages", count("com.lightningpom.core.."));
        subjects.put("layers", CLASSES.size());

        StringBuilder empty = new StringBuilder();
        subjects.forEach((rule, n) -> {
            if (n == 0) {
                empty.append("\n  ").append(rule).append(" matched no class");
            }
        });
        assertTrue(empty.length() == 0, "these rules currently guard nothing:" + empty);
    }

    /**
     * The exemption named in {@code alibaba_stays_inside_the_cloud_module} has no classes today. Asserted as
     * zero on purpose: it documents that the rule's left side is everything-but-an-empty-package, so the rule
     * is live but its carve-out is not, and it will fail the moment somebody puts a class in that package and
     * forgets that the carve-out was written as if it were populated.
     */
    @Test
    void the_cloudCarveOutHasNoClassesYetAndTheRuleIsStillLive() {
        int insideCarveOut = count("com.lightningpom.cloud.alibaba..");
        int outside = CLASSES.size() - insideCarveOut;

        assertEquals(
                0,
                insideCarveOut,
                "next-cloud-alibaba is a placeholder with no class; if that changes,"
                        + " re-read alibaba_stays_inside_the_cloud_module and confirm the exemption is still intended");
        assertTrue(outside > 100, "the rule's subject set is 'everything else', so it must stay large");
    }

    /**
     * A slice pattern is the reach of the rule that uses it, and it shrinks quietly: {@code *} does not cross a
     * package separator, so the shorter pattern {@code "com.lightningpom.(*)"} assigned 42 of the 242 imported
     * classes and every cycle through {@code core.usecase} or {@code infra.jdbc} was outside what
     * {@code no_cycles_between_top_level_modules} could see. This reads the constant the rule itself matches
     * with, so editing the pattern is editing what is checked here.
     *
     * <p>The layers rule needs no copy of its list: it carries
     * {@code ensureAllClassesAreContainedInArchitecture()}, which fails on a package nobody declared a layer
     * for, so forgetting a module is a red test rather than an unwatched dependency.
     */
    @Test
    void everyClassIsInASliceOfTheCyclesRule() {
        Set<String> inASlice = new HashSet<>();
        for (Slice slice : Slices.matching(ArchitectureTest.SLICE_PATTERN).of(CLASSES)) {
            slice.forEach(javaClass -> inASlice.add(javaClass.getFullName()));
        }
        List<String> outside = CLASSES.stream()
                .map(JavaClass::getFullName)
                .filter(name -> !inASlice.contains(name))
                .sorted()
                .toList();

        assertTrue(
                outside.isEmpty(),
                "these classes are in no slice, so no_cycles cannot report any" + " dependency of theirs (pattern = "
                        + ArchitectureTest.SLICE_PATTERN + "): " + outside);
    }

    /**
     * The reach of the core cycle rule is its slice pattern, measured the same way as the top-level one. Classes
     * in {@code com.lightningpom.core} itself are deliberately outside: they are shared vocabulary, not a
     * subpackage, and the rule's claim is about loops between subpackages. The floor names a ruler that stopped
     * matching, not today's count.
     */
    @Test
    void everyCoreSubpackageClassIsInASliceOfTheCoreCycleRule() {
        Set<String> inASlice = new HashSet<>();
        for (Slice slice : Slices.matching(PackageBoundaryArchitectureTest.CORE_SLICE_PATTERN)
                .of(CLASSES)) {
            slice.forEach(javaClass -> inASlice.add(javaClass.getFullName()));
        }
        List<String> outside = CLASSES.stream()
                .filter(javaClass -> javaClass.getPackageName().startsWith("com.lightningpom.core."))
                .map(JavaClass::getFullName)
                .filter(name -> !inASlice.contains(name))
                .sorted()
                .toList();
        assertTrue(
                outside.isEmpty(),
                "these classes sit below com.lightningpom.core but in no slice of the core cycle rule, so a loop"
                        + " through them cannot be reported (pattern = "
                        + PackageBoundaryArchitectureTest.CORE_SLICE_PATTERN
                        + "): " + outside);
        assertTrue(
                inASlice.size() > 150,
                "the core cycle rule's slices hold only " + inASlice.size()
                        + " classes - the pattern stopped matching, and a rule over no slices reports no cycles");
    }

    /** How many imported classes the ArchUnit package matcher selects — the same matcher the rules use. */
    private static int count(String packagePattern) {
        return (int) CLASSES.stream()
                .filter(JavaClass.Predicates.resideInAPackage(packagePattern)::test)
                .count();
    }

    private static int countControllers() {
        return (int) CLASSES.stream()
                .filter(javaClass -> javaClass.getSimpleName().endsWith("Controller") && !javaClass.isInnerClass())
                .count();
    }
}
