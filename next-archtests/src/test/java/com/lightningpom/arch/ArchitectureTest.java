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

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@AnalyzeClasses(
        packages = "com.lightningpom",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludePackageInfos.class})
class ArchitectureTest {

    @ArchTest
    static final ArchRule protocol_is_jdk_only = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.protocol..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "javax.servlet..",
                    "jakarta.servlet..",
                    "jakarta.websocket..",
                    "jakarta.annotation..",
                    "org.springframework..",
                    "com.fasterxml.jackson..",
                    "tools.jackson..",
                    "cn.hutool..",
                    "com.alibaba..")
            .because("the wire contract must stay mirrorable by any language and any JDK baseline");

    @ArchTest
    static final ArchRule agent_stays_out_of_the_web_stack = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "org.springframework.web..",
                    "org.springframework.boot..",
                    "jakarta.servlet..",
                    "jakarta.websocket..")
            .because("the agent runs on machines we do not administer and ships without a web container");

    @ArchTest
    static final ArchRule agent_file_bytes_only_move_through_the_admission_point = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent..")
            .and()
            .resideOutsideOfPackage("com.lightningpom.agent.file..")
            .and()
            .resideOutsideOfPackage("com.lightningpom.agent.upgrade..")
            .and()
            .resideOutsideOfPackage("com.lightningpom.agent.exec..")
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName("java.nio.file.Files")
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("java.nio.file.Paths")
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("java.nio.channels.FileChannel")
            .because("the old LightningPom owned a path check that its file manager never called; here a peer-"
                    + "supplied path may only reach the disk behind an admission point — FileRoots for the tenant"
                    + " file face, the upgrade staging root for self-upgrade — and forgetting is a build"
                    + " failure");

    /**
     * The execution policy resolves a peer-supplied working directory, so it names {@code Files} and
     * {@code Paths}: it inspects directories, it does not move bytes. The byte-moving half of the rule above
     * stays where it was - only the file manager and the upgrade staging may open a channel - and this rule
     * says so for the package that joined the agent with it.
     */
    @ArchTest
    static final ArchRule the_execution_policy_inspects_paths_but_never_moves_bytes = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent.exec..")
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName("java.nio.channels.FileChannel")
            .because("a working directory is resolved and inspected; the bytes of a file are not this"
                    + " package's business, and a policy that could open a channel could move what it"
                    + " was only asked to look at");

    /**
     * The exec package's containment is only a boundary if no other class can build a process around it. The command channel
     * and the service channel both end in a child process, and a caller that constructed its own
     * {@code ProcessBuilder} could set a directory the policy never resolved - the service channel did exactly
     * that before this rule existed. The self-upgrade helper is the one documented exemption: it launches a
     * locally verified binary and accepts no peer-supplied directory or environment.
     */
    @ArchTest
    static final ArchRule only_the_exec_package_builds_a_process = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent..")
            .and()
            .resideOutsideOfPackage("com.lightningpom.agent.exec..")
            .and()
            .doNotHaveFullyQualifiedName("com.lightningpom.agent.upgrade.AgentUpgradeWorker")
            .should()
            .callConstructor(ProcessBuilder.class)
            .because("a process is built through ProcessLauncher, where the policy owns the directory and the"
                    + " environment; anywhere else is a second door around the boundary. The upgrade helper is"
                    + " exempt by name: its helper is local and verified, and it takes no peer input");

    /**
     * The environment leak the policy closes is a {@code ProcessBuilder} starting with a copy of this JVM's
     * environment. Clearing it is only trustworthy if one place does it: a caller that "adds a variable" also
     * inherits the enrollment code, and nobody would notice until it was on a chain.
     */
    @ArchTest
    static final ArchRule process_environment_is_installed_in_one_place = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent..")
            .and()
            .doNotHaveFullyQualifiedName("com.lightningpom.agent.exec.ExecutionEnvironment")
            .should()
            .callMethod(ProcessBuilder.class, "environment")
            .because("ExecutionEnvironment.install is the one clear-and-write; a second call site is a second"
                    + " chance to extend an inherited environment instead of replacing it");

    /**
     * The directory a child runs in is the policy's decision, not the caller's. The rule is what makes "any
     * {@code builder.directory(} must sit on a resolved decision" checkable: only the exec package may call it,
     * and the only call there is ProcessLauncher's, whose argument is the decision's own directory.
     */
    @ArchTest
    static final ArchRule the_working_directory_comes_from_the_policy = noClasses()
            .that()
            .resideInAPackage("com.lightningpom.agent..")
            .and()
            .resideOutsideOfPackage("com.lightningpom.agent.exec..")
            .and()
            .doNotHaveFullyQualifiedName("com.lightningpom.agent.upgrade.AgentUpgradeWorker")
            .should()
            .callMethod(ProcessBuilder.class, "directory", java.io.File.class)
            .because("a directory outside the resolved decision is the bypass the service channel had; only"
                    + " ProcessLauncher may write it, from the decision the policy returned. The upgrade helper"
                    + " is the same documented exemption as above: it stages a local package under the agent's"
                    + " own data directory and takes no peer-supplied path");

    /**
     * One construction point for a dispatch. It is what lets the shape rules (argv, environment entitlement,
     * id assignment) be stated once; a use case that built its own record would silently skip them.
     */
    @ArchTest
    static final ArchRule command_dispatch_is_built_in_one_place = noClasses()
            .that()
            .doNotHaveFullyQualifiedName("com.lightningpom.core.command.CommandSpecFactory")
            .should()
            .callConstructor(com.lightningpom.protocol.CommandExecutionSpec.class)
            .because("CommandSpecFactory owns the shape; a second constructor call is a second set of rules");

    @ArchTest
    static final ArchRule control_plane_never_reaches_into_the_runner = noClasses()
            .that()
            .resideInAPackage("com.lightningpom..controlplane..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("com.lightningpom.runner..")
            .because("execution is isolated behind its own process and the protocol only");

    @ArchTest
    static final ArchRule alibaba_stays_inside_the_cloud_module = noClasses()
            .that()
            .resideOutsideOfPackage("com.lightningpom.cloud.alibaba..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("com.alibaba.nacos..", "com.alibaba.csp.sentinel..", "com.alibaba.cloud..")
            .because("the standalone delivery must run with zero external middleware");

    @ArchTest
    static final ArchRule core_does_not_depend_on_adapters_or_applications = noClasses()
            .that()
            .resideInAPackage("com.lightningpom..core..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "com.lightningpom.infra..",
                    "com.lightningpom.cloud..",
                    "com.lightningpom.controlplane..",
                    "com.lightningpom.runner..",
                    "com.lightningpom.agent..")
            .because("SPI definitions must not know their implementations");

    @ArchTest
    static final ArchRule no_service_locator = noClasses()
            .should()
            .callMethodWhere(target(nameMatching("getBean")))
            .because(
                    "collaborators are injected; LightningPom's Machine*Server beans reached each other through a locator and that is how the layering rotted");

    @ArchTest
    static final ArchRule controllers_do_not_touch_persistence = noClasses()
            .that()
            .resideInAPackage("..controlplane.controller..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "java.sql..",
                    "javax.sql..",
                    "com.lightningpom.infra.jdbc..",
                    "com.lightningpom.platform.infra.jdbc..",
                    "..repository..")
            .because("controllers call use cases, persistence belongs behind them");

    /**
     * Application services go through core ports, not straight at the JDBC driver — the dependency inversion
     * the hexagon promises has to hold at the application layer too, not only at the controller.
     *
     * <p>This list is empty. It used to name four system services as registered exceptions: platform-level rows
     * (installation settings, backups, upgrade checks, cross-tenant usage counts) with no tenant domain model to
     * put behind a port. That reasoning was wrong in one respect — "no tenant" is not the same as "no domain".
     * Installation settings are a domain, so they got `SystemSettingsStore`; usage aggregation is a domain, so
     * it got `UsageStatsStore`; and taking a
     * consistent snapshot of the installation's own database is a domain, so it got `PlatformDatabase`. The
     * ports live in `com.lightningpom.core.system`, the JDBC adapters in `next-infra-jdbc`, and the four
     * services now depend on the ports alone.
     *
     * <p>The registration stays as a ratchet rather than being deleted: a new bypasser reds, and a registered
     * exception that stops bypassing reds too, so the list can only shrink.
     */
    private static final Map<String, String> REGISTERED_JDBC_BYPASS = Map.of();

    @ArchTest
    static final ArchRule application_services_go_through_ports = classes()
            .that()
            .resideInAPackage("..controlplane.application..")
            .should(new ArchCondition<JavaClass>("go through core ports rather than the JDBC driver") {
                private final Set<String> bypassers = new TreeSet<>();

                @Override
                public void check(JavaClass clazz, ConditionEvents events) {
                    boolean bypasses = clazz.getDirectDependenciesFromSelf().stream()
                            .anyMatch(dependency -> {
                                String target = dependency.getTargetClass().getName();
                                return target.startsWith("org.springframework.jdbc.")
                                        || target.contains(".infra.jdbc.")
                                        || target.startsWith("com.lightningpom.infra.jdbc.");
                            });
                    if (!bypasses) {
                        return;
                    }
                    bypassers.add(clazz.getSimpleName());
                    if (!REGISTERED_JDBC_BYPASS.containsKey(clazz.getSimpleName())) {
                        events.add(
                                SimpleConditionEvent.violated(
                                        clazz,
                                        clazz.getSimpleName()
                                                + " reaches the JDBC driver directly; route it through a core port, or register"
                                                + " it in REGISTERED_JDBC_BYPASS with the reason it has no tenant domain model"));
                    }
                }

                @Override
                public void finish(ConditionEvents events) {
                    for (String registered : REGISTERED_JDBC_BYPASS.keySet()) {
                        if (!bypassers.contains(registered)) {
                            events.add(SimpleConditionEvent.violated(
                                    registered,
                                    "REGISTERED_JDBC_BYPASS still names " + registered
                                            + " but it no longer reaches the JDBC driver; shrink the registration"));
                        }
                    }
                }
            })
            .because("the application layer is inside the hexagon: persistence belongs behind core ports, and an"
                    + " exception is a registered decision with a reason, never a silent bypass");

    @ArchTest
    static final ArchRule controllers_live_in_the_control_plane = classes()
            .that()
            .haveSimpleNameEndingWith("Controller")
            .should()
            .resideInAnyPackage("..controlplane.controller..", "..internal..", "..client..")
            .because("the control plane is the only inbound surface that is assembled, secured and audited;"
                    + " a controller living anywhere else is a route the security chain never sees");

    /**
     * An upload may be measured, never swallowed. {@code MultipartFile.getBytes()} answers "how big is this?"
     * by loading it into memory first, which is the old project's upload path in one method call: every chunk
     * re-buffered, and the ceiling a no-op. A controller that wants the bytes has to stream them into the
     * spool, where the size is known while the copy is happening.
     */
    @ArchTest
    static final ArchRule uploads_are_streamed_not_buffered = noClasses()
            .that()
            .resideInAPackage("..controlplane.controller..")
            .should()
            .callMethodWhere(target(nameMatching("getBytes"))
                    .and(target(owner(nameMatching("org\\.springframework\\.web\\.multipart\\.MultipartFile")))))
            .because("a file crossing the boundary is copied in buffers, so its size can be refused while it"
                    + " arrives rather than after it has all been held in memory");

    /**
     * Public use-case entries with no operator in hand: the two hook/cron starts answer a door that proved
     * itself at the boundary, and the release finish continues a row whose start already recorded the actor.
     * Each names where its actor comes from; a caller-less entry outside this list is a default-deny gate
     * somebody forgot, so it stays red.
     */
    private static final Set<String> MACHINE_ENTRIES = Set.of(
            "StartBuildRunUseCase.startFromHook",
            "StartBuildRunUseCase.startFromCron",
            // P2#17: a public bearer-token door has no Principal - the token row names the tenant and the
            // creator whose rights are re-read, so the entry point takes those instead of a caller.
            "StartBuildRunUseCase.startFromTrigger",
            "RunBuildTriggerUseCase.run",
            // The alert evaluator runs from a scheduled scan under a per-tenant database lease. It reads facts
            // and advances state, writes no audit chain, and there is no operator session to name.
            "EvaluateAlertsUseCase.evaluateDue",
            // The monitor check runner is the same scheduled shape: the scheduler binds the legacy context and
            // calls it once per pass; it records state and notifications under the item's tenant, writes no
            // audit chain of its own, and there is no operator session behind a periodic probe.
            "RunMonitorChecksUseCase.runDue",
            // The upgrade expiry scan is the same shape: a scheduled pass over rows whose start already
            // recorded the actor. It marks an attempt the agent never answered as failed and touches no
            // machine, so inventing a Principal would claim a session that never existed.
            "ExpireStaleAgentUpgradesUseCase.expire",
            // The delivery worker is called by the evaluator under the same per-tenant lease; there is no
            // operator request behind a retry, and the row it moves already names the tenant.
            "DeliverAlertsUseCase.deliverDue",
            // The RBAC bootstrap is a system migration: it runs before any operator request and at tenant
            // creation, so there is no Principal to name. Its input is the fixed built-in seed, not a body.
            "RbacBootstrap.run",
            "RbacBootstrap.initializeTenant",
            // A release outlives the request that asked for it, so its terminal cannot name the operator's
            // session: the actor is the release row's own requestedBy, written by the start use case, and
            // this entry is the platform finishing what that row already records. Passing a Principal here
            // would invent a second answer to "who asked".
            "FinishBuildReleaseUseCase.finishTarget",
            "FinishBuildReleaseUseCase.finishBatch",
            // The service domain's two session-driven entries: an authenticated agent's session is the
            // caller, proved by its handshake, and there is no operator request behind a reconcile or a report.
            // The reconcile re-delivers rows this tenant already owns; the report is evidence about one of them.
            "ReconcileServicesUseCase.reconcile",
            "RecordServiceRuntimeUseCase.record",
            // The public script-trigger door proves itself with a bearer token the boundary resolves
            // to a row, and that row names the account whose current permissions are then reloaded. There is
            // no session behind the call, so naming a Principal parameter would claim one that never existed.
            "RunScriptTriggerUseCase.run",
            // Phase-two automatic entries have no operator session: the reconciler expires approvals, and
            // cron/webhook doors verify their own credential before starting a run with a recorded actor.
            "DecidePipelineApprovalUseCase.expire",
            "ReceivePipelineHookUseCase.receive",
            "RunPipelineUseCase.startAutomatic",
            // A chain event is the durable authorization record: the dispatcher rechecks the tenant-local
            // edge, downstream definition and lineage before this caller-less start records the chain as actor.
            "RunPipelineUseCase.startChain",
            // A child run is created by the executor from an already-authorized parent run; its actor is the
            // parent trigger's recorded actor, not a new operator session.
            "RunPipelineUseCase.startSubPipeline",
            // The cross-tenant child is authorized by the parent's bilateral CALL grant inside the creation
            // transaction; no operator session exists in the callee tenant.
            "RunPipelineUseCase.startCrossTenantSubPipeline",
            // The audit verifier's nested service fan-out: the outer use case has already checked the
            // operator's platform-admin authority and passes the tenant it asked about; these methods are the
            // port adapter that fans out to each audit service, not operator entry points.
            "SingleServiceQuery.chainAfter",
            "SingleServiceQuery.chainBefore",
            "SingleServiceQuery.services",
            "SingleServiceQuery.tenantTrail");

    @ArchTest
    static final ArchRule operator_use_cases_name_their_caller = classes()
            .that()
            .resideInAPackage("..core.usecase..")
            .should(new ArchCondition<JavaClass>("expose only operations that name their caller first") {
                @Override
                public void check(JavaClass clazz, ConditionEvents events) {
                    if (clazz.isRecord()) {
                        // A record inside a use case is the carrier for the answer, not an entry point
                        // somebody can call; its accessors are what the caller reads the result through.
                        // Records and only records: a nested non-record class still has to name its caller.
                        return;
                    }
                    for (JavaMethod method : clazz.getMethods()) {
                        if (!method.getModifiers().contains(JavaModifier.PUBLIC)) {
                            continue;
                        }
                        if (MACHINE_ENTRIES.contains(clazz.getSimpleName() + "." + method.getName())) {
                            // An entry with no operator at all: the caller proved itself with a secret the
                            // boundary verified before this call, and the chain records the door as actor.
                            // Inventing a Principal here would claim a session that never existed. A new
                            // caller-less entry has to be argued onto this list, not quietly added to it.
                            continue;
                        }
                        boolean namesCaller = !method.getRawParameterTypes().isEmpty()
                                && "com.lightningpom.core.security.Principal"
                                        .equals(method.getRawParameterTypes()
                                                .getFirst()
                                                .getName());
                        if (!namesCaller) {
                            events.add(SimpleConditionEvent.violated(
                                    method,
                                    method.getFullName()
                                            + " must take Principal as its first parameter, name a machine entry below,"
                                            + " or move out of core.usecase"));
                        }
                    }
                }
            })
            .because("default deny at the use-case entry cannot be forgotten the way an annotation can");

    /**
     * Kept as a constant because {@link ArchitectureRuleSubjectTest} measures how many classes this pattern
     * actually assigns to a slice: a pattern that quietly stops matching is a rule that quietly stops checking.
     */
    static final String SLICE_PATTERN = "com.lightningpom.(*)..";

    @ArchTest
    static final ArchRule no_cycles_between_top_level_modules = slices()
            // The trailing ".." is load-bearing: "com.lightningpom.(*)" matches only classes whose package is
            // exactly one segment deep, so before it was added this rule saw 42 of 242 classes and no cycle
            // through a sub-package (core.usecase -> infra.jdbc) could ever be reported.
            .matching(SLICE_PATTERN)
            .should()
            .beFreeOfCycles()
            .because("a cycle between modules is layering nobody can cite anymore - two modules that"
                    + " reach for each other stop being separately understandable, which is where the old"
                    + " LightningPom's layering rotted");

    /** Packages that stayed wire-level after the split: frame codec, receive spool and the key helpers. */
    private static final DescribedPredicate<JavaClass> WIRE_PACKAGES = DescribedPredicate.describe(
            "wire packages",
            clazz -> startsWith(clazz, "com.lightningpom.session") || startsWith(clazz, "com.lightningpom.credential"));

    private static final DescribedPredicate<JavaClass> PROTOCOL_PACKAGES =
            DescribedPredicate.describe("protocol packages", clazz -> startsWith(clazz, "com.lightningpom.protocol"));

    /** The shared core plus each service's own domain core, which every split module keeps under {@code *.core}. */
    private static final DescribedPredicate<JavaClass> CORE_PACKAGES =
            DescribedPredicate.describe("core packages", clazz -> {
                String pkg = clazz.getPackageName();
                return pkg.equals("com.lightningpom.core")
                        || pkg.startsWith("com.lightningpom.core.")
                        || pkg.contains(".core.")
                        || pkg.endsWith(".core")
                        // Cross-service clients are the split's port contracts: a service's core use cases name the
                        // client type directly (the implementation behind it is the HTTP adapter in the same package).
                        || pkg.contains(".client.")
                        || pkg.endsWith(".client")
                        // next-common's controlplane packages are shared kernel contracts and helpers (session
                        // listener events, frame constants, run acceptance), not a service's application layer.
                        || startsWith(clazz, "com.lightningpom.controlplane");
            });

    /**
     * Technology adapters after the split: JDBC/standalone infrastructure, cross-service clients, conformance
     * TCKs, the platform starter's shared infrastructure, and the adapter-shaped controlplane subpackages
     * (sockets, security filters, OIDC, transport and cipher adapters) that stayed beside the use cases.
     */
    private static final DescribedPredicate<JavaClass> ADAPTER_PACKAGES =
            DescribedPredicate.describe("adapter packages", clazz -> {
                String pkg = clazz.getPackageName();
                if (startsWith(clazz, "com.lightningpom.controlplane")) {
                    return false;
                }
                return startsWith(clazz, "com.lightningpom.infra")
                        || startsWith(clazz, "com.lightningpom.cloud")
                        || pkg.contains(".infra.")
                        || pkg.endsWith(".infra")
                        || pkg.contains(".tck.")
                        || pkg.endsWith(".tck")
                        || startsWith(clazz, "com.lightningpom.platform")
                        || pkg.contains(".controlplane.alert")
                        || pkg.contains(".controlplane.asset")
                        || pkg.contains(".controlplane.build")
                        || pkg.contains(".controlplane.crypto")
                        || pkg.contains(".controlplane.docker")
                        || pkg.contains(".controlplane.oidc")
                        || pkg.contains(".controlplane.service")
                        || pkg.contains(".controlplane.session")
                        || pkg.contains(".controlplane.terminal")
                        || pkg.contains(".controlplane.transfer")
                        || pkg.contains(".controlplane.upgrade")
                        || pkg.contains(".controlplane.variable");
            });

    /** Everything else (controllers, application services, configs, internal doors, agent, runner). */
    private static final DescribedPredicate<JavaClass> APPLICATION_PACKAGES = DescribedPredicate.describe(
            "application packages",
            clazz -> !PROTOCOL_PACKAGES.test(clazz)
                    && !WIRE_PACKAGES.test(clazz)
                    && !CORE_PACKAGES.test(clazz)
                    && !ADAPTER_PACKAGES.test(clazz));

    private static boolean startsWith(JavaClass clazz, String prefix) {
        String pkg = clazz.getPackageName();
        return pkg.equals(prefix) || pkg.startsWith(prefix + ".");
    }

    @ArchTest
    static final ArchRule layers = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Protocol")
            .definedBy(PROTOCOL_PACKAGES)
            .layer("Wire")
            .definedBy(WIRE_PACKAGES)
            .layer("Core")
            .definedBy(CORE_PACKAGES)
            .layer("Adapters")
            .definedBy(ADAPTER_PACKAGES)
            .layer("Applications")
            .definedBy(APPLICATION_PACKAGES)
            .whereLayer("Applications")
            .mayNotBeAccessedByAnyLayer()
            // Service adapters build on the shared platform adapters (JDBC helpers, config), which are
            // infrastructure too after the split; applications are still the only callers of either side.
            .whereLayer("Adapters")
            .mayOnlyBeAccessedByLayers("Adapters", "Applications")
            .whereLayer("Core")
            .mayOnlyBeAccessedByLayers("Adapters", "Applications")
            .whereLayer("Wire")
            .mayOnlyBeAccessedByLayers("Core", "Adapters", "Applications")
            .whereLayer("Protocol")
            .mayOnlyBeAccessedByLayers("Core", "Wire", "Adapters", "Applications")
            .ensureAllClassesAreContainedInArchitecture()
            .because("these five layers are the vocabulary every other boundary rule cites, and a"
                    + " dependency the matrix does not name is one nobody argued for; an absent layer is"
                    + " how the wire modules went unchecked");
}
