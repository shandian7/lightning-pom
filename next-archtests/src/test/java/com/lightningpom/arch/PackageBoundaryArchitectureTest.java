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

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * The package boundaries inside the control plane, and the cycle rule one level below the module one.
 *
 * <p>{@link ArchitectureTest} owns the module layering; these are the edges inside a single module, which that
 * rule cannot see because a whole module is one slice to it. They are measured, not aspirational: each was true
 * when it was written, and the class name says how to read a failure here - a package on the wrong side of an
 * edge, not a module.
 *
 * <p>It is a second {@code @AnalyzeClasses} class rather than more fields in {@link ArchitectureTest} on purpose:
 * palantir-java-format rewrites the whole file when it is touched (the formatter version moved since the file was
 * last formatted), so keeping this rule in a separate class avoids coupling an architecture edit to prose line
 * numbers. This class is where the next package edge belongs anyway.
 */
@AnalyzeClasses(
        packages = "com.lightningpom",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludePackageInfos.class})
class PackageBoundaryArchitectureTest {

    /**
     * The direction the security package must keep: a filter or a guard answers before a controller exists, so
     * importing the web layer from there would make the first layer depend on the last. Measured when the rule
     * was written: the three guards wrote the error body through the advice's nested {@code ErrorView}, and that
     * single record was the whole edge - which is why it is now a type of its own in {@code controlplane.error}.
     */
    @ArchTest
    static final ArchRule security_never_depends_on_controllers = noClasses()
            .that()
            .resideInAPackage("..controlplane.security..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..controlplane.controller..")
            .because("the chain and its guards run before a controller and must not reach into the web layer below");

    /**
     * The HTTP boundary and the wire boundary are two transports with one owner each: a controller answers a
     * request through a use case, while {@code controlplane.session} owns one machine's socket. Neither imports
     * the other on today's tree; keeping it that way is what stops the socket from being driven from a route.
     */
    @ArchTest
    static final ArchRule controllers_never_depend_on_the_session_package = noClasses()
            .that()
            .resideInAPackage("..controlplane.controller..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..controlplane.session..")
            .because("a controller reaches a machine through a use case; the socket belongs to the session");

    @ArchTest
    static final ArchRule the_session_package_never_depends_on_controllers = noClasses()
            .that()
            .resideInAPackage("..controlplane.session..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..controlplane.controller..")
            .because("the wire side answers frames, so a dependency on the HTTP boundary points the wrong way");

    /**
     * The peer faces are separate adapters: the asset/file manager is one, and transfer, docker and terminal are
     * the other three. The asset package depends on none of them on today's tree, and keeping that true is what
     * lets one face move or be replaced without dragging the others along.
     */
    @ArchTest
    static final ArchRule assets_do_not_reach_the_peer_web_modules = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.asset.controlplane.asset..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "com.lightningpom.asset.controlplane.transfer..",
                    "com.lightningpom.asset.controlplane.docker..",
                    "com.lightningpom.asset.controlplane.terminal..")
            .because("the file manager is one peer face; the other three are separate adapters it should not know");

    /**
     * The reach of the core cycle rule is its slice pattern, measured class by class in
     * {@link ArchitectureRuleSubjectTest} so a rename cannot silently shrink what the rule checks.
     */
    static final String CORE_SLICE_PATTERN = "com.lightningpom.core.(*)..";

    /**
     * The module-level cycle rule cannot see a loop inside one module: a module is a slice, so
     * {@code core.usecase -> core.identity -> core.usecase} was inside one slice and reported as no cycle at all.
     * This is the same rule one level down, where a slice is a {@code core} subpackage. Measured when it was
     * added: the one loop it found was the sign-in resolver importing a use case only to borrow an audit action
     * constant, which is why that constant moved to {@code core.audit}.
     */
    @ArchTest
    static final ArchRule no_cycles_between_core_subpackages = slices().matching(CORE_SLICE_PATTERN)
            .should()
            .beFreeOfCycles()
            .because("the module-level cycle rule cannot see inside one slice, and the first loop it missed was"
                    + " a use case reaching back through the identity package for a constant; core is the layer"
                    + " every other rule leans on, so this is where layering rots first");
}
