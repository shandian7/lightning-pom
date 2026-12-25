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
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Every method a core port declares is either called by somebody in the production code, or is on this list
 * with a reason.
 *
 * <p>This is the axis an earlier hand survey found: {@code TransferLedger.collect} had a declaration, two
 * adapters and a TCK, and no caller for three rounds — so a documented rule ("rows too old to be evidence get
 * pruned") was really a claim about a method nothing ever ran. The same shape can appear on any other port,
 * and nobody is going to re-read fifteen interfaces twice.
 *
 * <p>Called is read from bytecode, not from a text search, and a call counts only when the caller is a
 * different class than the owner of the called method. That is what stops a port's own default body, or an
 * adapter calling itself, from certifying its own wiring.
 *
 * <p>Both directions are asserted, for the reason {@code ProtocolWireInventoryTest} asserts both: an uncalled
 * method outside the reserved list fails, and a reserved method that <em>gains</em> a caller fails too,
 * because at that point the reservation note is the lie.
 */
class PortMethodWiringInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /** The ports are the interfaces the core declares for its adapters and gateways. */
    private static final String CORE_PACKAGE = "com.lightningpom.core";

    /** Declared by a port, called by no production class today. Each entry says why that is not an oversight. */
    private static final Map<String, String> RESERVED = reserved();

    private static Map<String, String> reserved() {
        Map<String, String> out = new LinkedHashMap<>();
        out.putAll(Map.of(
                "PermissionContext$CheckedSupplier.get",
                        "the JDK 25 ScopedValue migration's checked-exception adapter for the servlet filter: its get"
                                + " is invoked by ScopedValue.call through the lambda, not by a source-level call in"
                                + " production code, so a textual call search cannot see it. The filter's"
                                + " PermissionContextFilterTest exercises both the success and the IOException path.",
                "PermissionContext$ThrowingSupplier.get",
                        "the throwable-tolerant twin of CheckedSupplier for the JUnit legacy-entry extension: its get"
                                + " runs through the work::get method reference inside legacyEntryThrown, which the same"
                                + " bytecode scan cannot read as a call. Every module's LegacyContextExtension drives"
                                + " it, so the interceptor shape is exercised even though no production source names it.",
                "BuildConfigStore.findByName",
                        "the one-name-per-tenant rule is the unique index uq_build_config_name, which the create"
                                + " and update paths read back through the violation (the same shape the agent"
                                + " roster uses) - asking here first would be the read-then-decide shape an earlier"
                                + " cleanup removed from the ports. The lookup exists for tests to observe a row"
                                + " without writing, and its renderer is the build screen.",
                "GitRepositoryStore.findByUrl",
                        "the same create-path boundary: a build configuration will name a repository by url, and the create"
                                + " path refuses duplicates through the unique index rather than through a read-then-write"
                                + " here. The method is the lookup half of that promise and is exercised by"
                                + " JdbcGitRepositoryStoreTest until then."));
        out.putAll(Map.of(
                "AgentSessionTaskStore.find",
                        "test-only task observation by UUID; production transitions use the conditional claim/complete"
                                + " methods, so a read-before-write here would be the race the queue avoids",
                "AgentStore.markRunningCommandsAdvertised",
                        "compatibility surface for in-memory adapters; production JDBC activation writes the monotonic flag"
                                + " in the same conditional UPDATE as lastSeen/version"));
        out.putAll(Map.of(
                "EnrollmentCodeStore.find",
                        "redemption goes through redeem, which claims the row and checks its"
                                + " expiry in the same statement, and that is the only production path. This is the"
                                + " non-consuming read next to it: a caller that asked here first would be reading a state"
                                + " it then decides on, which is the shape an earlier cleanup removed from the other ports and the"
                                + " shape redeem's own javadoc warns about. Nothing may start calling it; tests use it to"
                                + " observe a row without spending it.",
                "AgentStore.findByName",
                        "the rule it looks like - one name per tenant - is enforced by the statement"
                                + " itself rather than by a read before it: uq_agent_name (V2, both engines) plus"
                                + " JdbcAgentStore.save, which translates that violation into AgentNameAlreadyTakenException."
                                + " A pre-check through this method is the read-then-decide shape an earlier cleanup took off the"
                                + " ports, so nothing should start calling it. It stays because tests read a row back by"
                                + " name; deleting it is open work.",
                "BuildReleaseRollbackStore.recentForBatch",
                        "the bounded non-paged read is the fallback behind pageRecentForBatch for adapters without"
                                + " a database, and the only production caller is the interface's own default; the"
                                + " JDBC adapter counts and limits in the engine. Tests use it to read rows back"
                                + " without asserting a page, and the console's history route never calls it.",
                "BuildReleaseFileStore.forTarget",
                        "the per-target read is the detail a future rollback screen needs ('what did this release"
                                + " touch on this machine'); the driver reads the whole batch once instead of"
                                + " querying per target. Tests use it to hold the target scoping claim; nothing"
                                + " starts calling it from a loop.",
                "ScriptStore.findByName",
                        "the same shape as AgentStore.findByName: one name per tenant is"
                                + " enforced by uq_script_name (V19, both engines) plus JdbcScriptStore, which translates"
                                + " that violation into ScriptNameTakenException. A pre-check through this method would"
                                + " be the read-then-decide shape an earlier cleanup removed. It stays because tests read a row"
                                + " back by name.",
                "AuditChainQuery.chainBefore",
                        "the backward page of the audit trajectory port: the trail reader walks forward and orders"
                                + " by occurrence time, so nothing calls the backward half yet; the audit-service"
                                + " store tests exercise it directly."));
        out.putAll(Map.of(
                "PipelineChainStore.dueEvents",
                        "the read half of the chain outbox claim: production enters through claimDueEvents, which"
                                + " composes this scan for the sqlite per-row path, so a caller outside the adapter"
                                + " would reintroduce the read-then-claim race claimDueEvents closes. The sqlite chain"
                                + " tests read the due set through it to hold the predicate without spending a lease.",
                "PipelineChainStore.claimEvent",
                        "the per-row CAS that claimDueEvents composes inside the adapter for non-MySQL engines; the"
                                + " call sits in the adapter itself, and this scan counts only calls made from another"
                                + " class, so it cannot see it. The sqlite claim tests call it directly to hold the"
                                + " token and attempts semantics."));
        // V154 AI catalog: the counts guard deletes inside JdbcAiCatalogStore itself, so they are not separate
        // port calls from a use case. They stay on the port for store tests and for the catalog views, which
        // read the same totals through the adapter's own statements.
        out.put(
                "AiCatalogStore.countProviderModels",
                "the provider-delete guard lives inside JdbcAiCatalogStore.deleteProvider in the same statement"
                        + " family; a use-case pre-check would be read-then-decide across tenants. Store tests call"
                        + " the count directly to pin the guard.");
        out.put(
                "AiCatalogStore.countProviderCredentials",
                "the other half of that provider-delete guard, enforced in the same adapter method; the count is"
                        + " installation-wide by design because any tenant's key can block a catalog deletion.");
        out.put(
                "AiCatalogStore.countModelPreferences",
                "the model-delete guard lives inside JdbcAiCatalogStore.deleteModel; tenant preferences are the"
                        + " children that keep a catalog row alive, and the service clears them before deleting.");
        // Optimistic concurrency moved both writers onto the conditional forms below. The unconditional
        // methods stay as adapter compatibility/test observation surfaces only; no production path may call
        // them, because they would overwrite a concurrently edited rule and lose its updatedAt.
        out.putAll(Map.of(
                "AlertRuleStore.update",
                "the production edit path is UpdateAlertRuleUseCase.updateIfUnchanged, which carries the"
                        + " caller's snapshot stamp and refuses a lost update. This unconditional shape remains for"
                        + " in-memory adapters and store tests only.",
                "AlertRuleStore.silence",
                "the production silence path is SilenceAlertRuleUseCase.silenceIfUnchanged, which carries the"
                        + " caller's snapshot stamp and refuses a lost update. This unconditional shape remains for"
                        + " in-memory adapters and store tests only."));
        out.put(
                "MetricHistoryStore.appendSample",
                "the gateway session writes samples through its own MetricSampleSink bridge; the observability"
                        + " JDBC store implements this port and its reader uses the history queries. The split's"
                        + " cross-service sink wiring is open work, so no production class calls this method through"
                        + " the port type yet.");
        return Map.copyOf(out);
    }

    /**
     * Floors for the measuring instrument, not for the ports: a scan that quietly found nothing would make both
     * assertions above pass forever, which is the failure mode two earlier scans each hit once.
     */
    private static final int PORTS_FLOOR = 13;

    private static final int DECLARED_METHODS_FLOOR = 50;

    @Test
    void everyPortMethodIsCalledOrExplicitlyReserved() {
        Set<String> calls = productionCalls();
        List<String> uncalled = new ArrayList<>();
        for (Map.Entry<String, Set<String>> port : ports().entrySet()) {
            // reserved keys name the port the way a reader names it in prose: by simple type name.
            String named = simpleName(port.getKey());
            for (String signature : port.getValue()) {
                String method = signature.substring(0, signature.indexOf('('));
                if (isCalled(port.getKey(), signature, calls) || RESERVED.containsKey(named + "." + method)) {
                    continue;
                }
                uncalled.add(named + "." + signature);
            }
        }
        assertTrue(
                uncalled.isEmpty(),
                "these port methods are declared but nothing in the production code calls"
                        + " them, so the port advertises a capability the platform never runs: " + uncalled
                        + "\nif one is deliberately unwired, add it to RESERVED naming what enforces its rule instead"
                        + " and where the open work is; otherwise call it, or delete it");
    }

    @Test
    void reservedPortMethodsStillHaveNoCaller() {
        Set<String> calls = productionCalls();
        Map<String, Set<String>> ports = ports();
        List<String> nowCalled = new ArrayList<>();
        for (String reserved : RESERVED.keySet()) {
            int split = reserved.lastIndexOf('.');
            String port = portOf(ports, reserved.substring(0, split));
            String method = reserved.substring(split + 1);
            Set<String> signatures = port == null ? null : ports.get(port);
            if (signatures == null) {
                nowCalled.add(reserved + " (no such port method any more - the reason is filed under a port"
                        + " that no longer declares it)");
                continue;
            }
            for (String signature : signatures) {
                if (signature.startsWith(method + "(") && isCalled(port, signature, calls)) {
                    nowCalled.add(reserved + "." + signature.substring(signature.indexOf('(')));
                }
            }
        }
        assertTrue(
                nowCalled.isEmpty(),
                "these reserved port methods now have a production caller, so the"
                        + " reservation note is stale and has to be replaced by the wiring it describes: " + nowCalled);
    }

    @Test
    void theScanSeesTheWholePortSurface() {
        Map<String, Set<String>> ports = ports();
        int methods = ports.values().stream().mapToInt(Set::size).sum();
        Set<String> named = new TreeSet<>();
        for (String port : ports.keySet()) {
            named.add(simpleName(port));
        }
        System.out.println("[ports] ports=" + ports.size() + " declaredMethods=" + methods
                + " reserved=" + RESERVED.size() + " productionCalls="
                + productionCalls().size()
                + " portNames=" + named);
        assertTrue(
                ports.size() >= PORTS_FLOOR,
                "the scan found " + ports.size() + " core ports, below the floor of "
                        + PORTS_FLOOR
                        + " this inventory was built against - the measuring instrument has a problem, not"
                        + " the ports");
        assertTrue(
                methods >= DECLARED_METHODS_FLOOR,
                "the scan found " + methods + " port methods, below the floor" + " of " + DECLARED_METHODS_FLOOR
                        + ", so declarations are being missed rather than called");
    }

    /** Core ports now live in each service's own {@code *.core.*} package; client copies are transport contracts. */
    private static boolean isPortPackage(String pkg) {
        return pkg.startsWith("com.lightningpom.core") || pkg.contains(".core.");
    }

    /** port full class name -> every signature it declares. */
    private static Map<String, Set<String>> ports() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (JavaClass clazz : CLASSES) {
            if (!clazz.isInterface() || !isPortPackage(clazz.getPackageName())) {
                continue;
            }
            Set<String> signatures = new LinkedHashSet<>();
            for (JavaMethod method : clazz.getMethods()) {
                if (method.getModifiers().contains(JavaModifier.SYNTHETIC)) {
                    continue;
                }
                // A port capability is what an adapter implements or overrides; a private/static helper
                // (LoginThrottle.digest) is shared machinery, not a capability, and its only callers are
                // the interface's own methods - which productionCalls() deliberately does not count.
                if (method.getModifiers().contains(JavaModifier.PRIVATE)
                        || method.getModifiers().contains(JavaModifier.STATIC)) {
                    continue;
                }
                signatures.add(signature(method));
            }
            if (!signatures.isEmpty()) {
                out.put(clazz.getName(), signatures);
            }
        }
        return out;
    }

    /** {@code ownerFullName#method(Type,Type)} for every call a production class makes at another class. */
    private static Set<String> productionCalls() {
        Set<String> called = new LinkedHashSet<>();
        for (JavaClass clazz : CLASSES) {
            for (JavaMethodCall call : clazz.getMethodCallsFromSelf()) {
                JavaClass owner = call.getTargetOwner();
                if (owner.equals(clazz)) {
                    continue;
                }
                called.add(owner.getName() + "#"
                        + signature(call.getTarget().getName(), call.getTarget().getRawParameterTypes()));
            }
        }
        return called;
    }

    /**
     * Called on the port, on one of its super-interfaces, or on any class implementing it: an adapter's override
     * is the same delivery, and code holding the concrete adapter type is still production code using the
     * capability.
     *
     * <p>The sub-interface half exists because {@code PipelineStore} is a real port that extends the consumer
     * facets ({@code PipelineRunQueries}, {@code PipelineStageWriter}, ...). The composition root and the executor
     * tick deliberately hold the facade, so their calls name {@code PipelineStore} even though the declaration
     * lives on a facet; counting only the declaring facet would report every one of those capabilities as
     * unwired while the platform runs them. A call through any interface between the facet and the caller is the
     * same delivery, exactly as an adapter's override already counted.
     */
    private static boolean isCalled(String port, String signature, Set<String> calls) {
        for (JavaClass face : CLASSES) {
            if (!face.isInterface() || (!face.getName().equals(port) && !implementsPort(face, port))) {
                continue;
            }
            if (calls.contains(face.getName() + "#" + signature)) {
                return true;
            }
        }
        for (JavaClass clazz : CLASSES) {
            if (clazz.isInterface() || !implementsPort(clazz, port)) {
                continue;
            }
            if (calls.contains(clazz.getName() + "#" + signature)) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsPort(JavaClass clazz, String port) {
        for (JavaClass face : clazz.getAllRawInterfaces()) {
            if (face.getName().equals(port)) {
                return true;
            }
        }
        return false;
    }

    private static String simpleName(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return fullName.substring(lastDot + 1);
    }

    /** the port a reserved note names, or null when no scanned port carries that simple name any more. */
    private static String portOf(Map<String, Set<String>> ports, String named) {
        for (String port : ports.keySet()) {
            if (simpleName(port).equals(named)) {
                return port;
            }
        }
        return null;
    }

    private static String signature(JavaMethod method) {
        return signature(method.getName(), method.getRawParameterTypes());
    }

    /** {@code method(Type,Type)}, the way both a declaration and a call site spell it after erasure. */
    private static String signature(String name, List<JavaClass> params) {
        List<String> spelled = new ArrayList<>();
        for (JavaClass type : params) {
            spelled.add(type.getSimpleName());
        }
        return name + "(" + String.join(",", spelled) + ")";
    }
}
