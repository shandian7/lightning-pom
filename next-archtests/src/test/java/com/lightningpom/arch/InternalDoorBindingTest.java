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

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.http.HttpHeaders;

/**
 * An internal door must bind its caller through the module's helper, not read the identity itself.
 *
 * <p>The internal routes carry the caller in headers ({@code X-LightningPom-Tenant/User/Roles}), and each module
 * turns those into a {@code Principal} in exactly one place: asset converges on the platform starter's
 * {@code InternalCallers}, pipeline keeps its own {@code InternalCaller} because it speaks a different model
 * (request-body identity bound to tenant OWNER). A controller that called {@code HttpHeaders.getFirst} directly
 * would be a second answer to "who is calling", and a controller that built its own {@code PermissionSnapshot}
 * would be a second answer to "what may they do" - the same drift the deleted asset copy of {@code InternalCallers}
 * already demonstrated.
 *
 * <p>Two registered exemptions, each argued here rather than silently allowed:
 * <ul>
 *   <li>{@code BuildGatewayInternalController} reads {@code X-LightningPom-Agent}, which names the machine a build
 *       frame goes to, not a caller; the body is the frame, so the runner cannot also be a body field.</li>
 *   <li>{@code pipeline.internal.InternalCaller} is the helper this rule protects, not a bypass of it.</li>
 * </ul>
 */
@AnalyzeClasses(
        packages = "com.lightningpom",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludePackageInfos.class})
class InternalDoorBindingTest {

    /** Reads the destination machine off its own header; the only registered header exemption. */
    private static final String MACHINE_HEADER_READER =
            "com.lightningpom.gateway.internal.BuildGatewayInternalController";

    /** The pipeline's own helper: request-body identity bound to tenant OWNER. */
    private static final String PIPELINE_HELPER = "com.lightningpom.pipeline.internal.InternalCaller";

    @ArchTest
    static final ArchRule internal_doors_do_not_read_caller_headers_themselves = noClasses()
            .that()
            .resideInAPackage("..internal..")
            .and()
            .doNotHaveFullyQualifiedName(MACHINE_HEADER_READER)
            .should()
            .callMethod(HttpHeaders.class, "getFirst", String.class)
            .because("an internal door binds its caller through the module helper (starter InternalCallers for"
                    + " asset, pipeline InternalCaller for pipeline); reading the tenant/user/roles headers here is"
                    + " a second, unnoticed answer to who is calling. The build gateway reads X-LightningPom-Agent,"
                    + " a machine id rather than a caller, and stays exempt");

    @ArchTest
    static final ArchRule internal_doors_do_not_build_their_own_permission_snapshot = noClasses()
            .that()
            .resideInAPackage("..internal..")
            .and()
            .doNotHaveFullyQualifiedName(PIPELINE_HELPER)
            .should()
            .callConstructor(com.lightningpom.core.security.PermissionSnapshot.class)
            .because("the authority a call runs under is assembled by the helper that owns the caller model; a"
                    + " hand-built snapshot inside an internal controller is how the deleted asset InternalCallers"
                    + " copy drifted from the starter one");
}
