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
 * A use case that receives a {@code Principal} has exactly two honest shapes: it asks the authorizer whether
 * this caller may do this to this tenant, or it acts only on the caller's own identity and says so. This
 * inventory pins that both shapes are visible, because the second one is not a rule anybody reads in the
 * code - it is five classes that never call {@code RoleBasedAuthorizer.require}, and a sixth one could be
 * added beside them without anything getting redder.
 *
 * <p>The reason this is worth a build check rather than a comment is the class of hole two earlier audits
 * found from the other side: a correct authorization table plus a call site that never
 * consults it is a silent overreach. Those two pinned that the routes ask. This pins that the use cases ask.
 *
 * <p>This scan deliberately does not read action names: whether a call pairs the right Action (including a
 * file's {@code ACTION} alias) with the right resource type is the job of {@code ActionCatalogInventoryTest},
 * which resolves each file's alias before comparing the pairing with the catalog.
 *
 * <p>Reading is from bytecode: a class "asks" when one of its own method calls targets {@code require} on the
 * authorizer type. That is the same instrument the port-wiring inventory uses, and it is why the floors
 * below check the ruler as well as the surface - the first version of this file read the authorizer's name
 * wrong and would have reported all twenty-four classes as unauthorised if the floor had not caught it.
 */
class UseCaseAuthorizationInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    private static final String USE_CASE_PACKAGE = "com.lightningpom.core.usecase";
    private static final String AUTHORIZER = "com.lightningpom.core.security.RoleBasedAuthorizer";
    private static final String PRINCIPAL = "com.lightningpom.core.security.Principal";

    /**
     * Use cases that take a caller and never ask the authorizer. Each entry names what limits the operation
     * instead - all of them are things the class does in its own body, not things it promises elsewhere - so
     * the exemption is a claim that can be falsified by reading that body.
     */
    private static final Map<String, String> ACTS_ONLY_ON_THE_CALLER = allSelfScoped();

    /**
     * Two maps because {@code Map.of} stops at ten pairs, and the MFA use cases alone are five. The merged view is
     * what the assertions read, so splitting the literal changes nothing about the claim.
     */
    private static Map<String, String> allSelfScoped() {
        Map<String, String> all = new LinkedHashMap<>(Map.of(
                "MfaStatusUseCase",
                        "reads the registration for caller.id() and answers booleans about it; no other"
                                + " identity is accepted as an argument.",
                "BeginMfaEnrollmentUseCase",
                        "writes the pending registration for caller.id(); the only account name"
                                + " it can reach is the caller's own, and the secret is returned once to that caller.",
                "ConfirmMfaEnrollmentUseCase",
                        "the row is looked up by caller.id() and the code is proved against"
                                + " that row; the tenant is taken from the caller only to place the audit event.",
                "DisableMfaUseCase",
                        "caller.id() names the row being deleted, and the current code is the gate -"
                                + " removing your own factor is a credential act, not a permission over somebody else.",
                "VerifyMfaLoginUseCase",
                        "the caller is the Principal the password just proved, and the method only"
                                + " answers whether that account's own registration accepted a code; no tenant resource is"
                                + " read."));
        all.putAll(Map.of(
                "AwaitingPasswordChangeUseCase",
                        "reads the account named by caller.id() and answers one boolean"
                                + " about it; no other person is reachable through this method because no other identity is"
                                + " accepted as an argument.",
                "ChangePasswordUseCase",
                        "the subject is caller.id() and the gate is the current password, which the"
                                + " hasher verifies against that account's own stored hash - the boundary is a credential,"
                                + " not a role, which is why no Action exists for it.",
                "ListOwnTenantsUseCase",
                        "asks UserStore.membershipsOf for caller.id(), so the list it returns is"
                                + " structurally the caller's own memberships; there is no tenant parameter to abuse. Its one"
                                + " extra read, TenantStore.displayNameOf, is asked once per row of that same list with the"
                                + " tenant id taken from the membership rather than from anything the caller typed - the bound"
                                + " is the same one, so still no Action applies.",
                "RecordOperatorLoginUseCase",
                        "writes one audit event about a caller who has just authenticated,"
                                + " into that caller's own tenant; granting nothing and reading nothing, it cannot widen"
                                + " anyone's reach.",
                "ReadOwnAccountTrailUseCase",
                        "walks the caller's tenant chain and keeps only rows whose target is"
                                + " the caller's own address, one action bound to one id space in both directions: a lifecycle"
                                + " row (identity.user.create, identity.bootstrap) only when it carries user/<caller's login"
                                + " name>, every other row only when it carries user/<caller.id()>. Both strings are built"
                                + " from the authenticated principal (the login name comes from the roster looked up by that"
                                + " same id, and login names are globally unique). The binding is what closes the collision an"
                                + " account named after another account's id would open - on the attacker's side and on the"
                                + " victim's side (two hardening rounds) - and a login name whose shape is a canonical account id is"
                                + " refused at creation (AccountPolicy) as the second lock. That structural scope is why"
                                + " an earlier decision filed it here instead of granting READ_AUDIT to an account that owes a password"
                                + " change.",
                "ViewPermissionsUseCase",
                        "resolves only caller.tenant() and caller.userId() and returns that one caller's"
                                + " snapshot; no other user or tenant can be named by the request, and it writes nothing.",
                "ManagePlatformAdminsUseCase",
                        "checks the platform_admin row for the caller before every read or write; a tenant"
                                + " OWNER has no entry there and is refused, and the platform list is not a tenant role.",
                "SelectTenantUseCase",
                        "refuses before anything else when the account holds no role in the target"
                                + " tenant (rolesOf(person, target) empty throws AuthorizationException), so membership in"
                                + " the named tenant is the check; deliberately no Action, since every role may step into a"
                                + " tenant it already belongs to."));
        all.putAll(
                Map.of(
                        "ListPlatformTenantsUseCase",
                                "checks the platform_admin row for the caller before listing the global tenant registry.",
                        "CreatePlatformTenantUseCase",
                                "checks the platform_admin row and an active owner account; the caller never becomes a member"
                                        + " of the created tenant.",
                        "SetTenantStatusUseCase",
                                "checks the platform_admin row before changing a tenant's lifecycle state.",
                        "RotateCredentialKeysUseCase",
                                "checks the platform_admin row for the caller before re-sealing: the write crosses every"
                                        + " tenant's credential rows, so no tenant role can reach it, and the caller's tenant only"
                                        + " scopes the audit event.",
                        "ViewCredentialKeyringUseCase",
                                "checks the platform_admin row for the caller before reading the global keyring counts; a"
                                        + " tenant role can reach none of those rows.",
                        "ListFleetAgentsUseCase",
                                "checks the platform_admin row for the caller before sweeping the tenant roster;"
                                        + " the sweep itself is one scoped read per tenant - the standalone bootstrap included -"
                                        + " so no row outside the roster's tenants can be named by the request, and it writes"
                                        + " nothing.",
                        "ManagePipelineQuotaUseCase",
                                "checks the platform_admin row for the caller before every global queue read, policy write,"
                                        + " manual admission or expiry; no tenant role can reach those cross-tenant operations."));
        return Map.copyOf(all);
    }

    /** Floors for the instrument: a scan that quietly found nothing would make the two claims above pass forever. */
    private static final int USE_CASES_FLOOR = 24;

    private static final int ASKING_FLOOR = 19;

    @Test
    void everyUseCaseThatTakesACallerEitherAsksTheAuthorizerOrSaysWhatLimitsIt() {
        List<String> unregistered = new ArrayList<>();
        for (JavaClass clazz : takesACaller()) {
            String named = clazz.getSimpleName();
            if (!asks(clazz) && !ACTS_ONLY_ON_THE_CALLER.containsKey(named)) {
                unregistered.add(named);
            }
        }
        assertTrue(
                unregistered.isEmpty(),
                "these use cases receive a Principal and never consult"
                        + " RoleBasedAuthorizer.require, and they are not filed as acting only on the caller: "
                        + unregistered
                        + "\neither ask for an Action, or add the class with a sentence about what its own body limits -"
                        + " a caller argument that decides nothing is exactly how a silent overreach ships");
    }

    @Test
    void theClassesFiledAsActingOnTheCallerStillNeverAskTheAuthorizer() {
        List<String> nowAsking = new ArrayList<>();
        for (String filed : ACTS_ONLY_ON_THE_CALLER.keySet()) {
            JavaClass clazz = useCase(filed);
            if (clazz == null) {
                nowAsking.add(filed + " (no such use-case class any more - the note is filed under a type that"
                        + " no longer exists)");
                continue;
            }
            if (asks(clazz)) {
                nowAsking.add(filed);
            }
        }
        assertTrue(
                nowAsking.isEmpty(),
                "these use cases now do ask the authorizer, so the exemption note is the"
                        + " lie and has to go: " + nowAsking
                        + " - and if the Action they ask for is one they did not need before, that is a capability"
                        + " change somebody should see in review");
    }

    @Test
    void theScanSeesTheWholeUseCaseSurface() {
        Set<JavaClass> taking = takesACaller();
        Set<String> asking = new TreeSet<>();
        for (JavaClass clazz : taking) {
            if (asks(clazz)) {
                asking.add(clazz.getSimpleName());
            }
        }
        System.out.println("[cases] principalTaking=" + taking.size() + " asking=" + asking.size()
                + " filedWithoutAction=" + ACTS_ONLY_ON_THE_CALLER.size() + " authorizerMethods="
                + authorizerRequireMethods());
        assertTrue(
                taking.size() >= USE_CASES_FLOOR,
                "the scan found " + taking.size()
                        + " use-case methods taking a Principal, below the floor of " + USE_CASES_FLOOR
                        + " this inventory was built against - the scan is broken, not the use cases");
        assertTrue(
                asking.size() >= ASKING_FLOOR,
                "the scan counted " + asking.size() + " use cases asking the"
                        + " authorizer, below the floor of " + ASKING_FLOOR + " - either authorisation stopped being"
                        + " asked, or the call is no longer being recognised, and the first assertion above would then"
                        + " be reporting a pile of holes for the wrong reason");
        assertTrue(
                authorizerRequireMethods() >= 1,
                "no " + AUTHORIZER + " method named require was found, so"
                        + " the type this inventory reads against is not the one the use cases call");
    }

    /** Use-case classes in {@code core.usecase} with at least one public method whose first parameter is a Principal. */
    private Set<JavaClass> takesACaller() {
        Set<JavaClass> out = new LinkedHashSet<>();
        for (JavaClass clazz : CLASSES) {
            if (!isUseCasePackage(clazz.getPackageName()) || clazz.isInterface()) {
                continue;
            }
            for (JavaMethod method : clazz.getMethods()) {
                if (method.getModifiers().contains(JavaModifier.PUBLIC) && firstParameterIsPrincipal(method)) {
                    out.add(clazz);
                }
            }
        }
        return out;
    }

    private static boolean firstParameterIsPrincipal(JavaMethod method) {
        List<JavaClass> parameters = method.getRawParameterTypes();
        return !parameters.isEmpty() && PRINCIPAL.equals(parameters.getFirst().getName());
    }

    /** True when the class itself calls require on the authorizer type - a private wrapper still lands here. */
    private static boolean asks(JavaClass clazz) {
        for (JavaMethodCall call : clazz.getMethodCallsFromSelf()) {
            if (AUTHORIZER.equals(call.getTargetOwner().getName())
                    && ("require".equals(call.getName())
                            || "requireRows".equals(call.getName())
                            || "requireRow".equals(call.getName()))) {
                return true;
            }
        }
        return false;
    }

    private static int authorizerRequireMethods() {
        int found = 0;
        for (JavaClass clazz : CLASSES) {
            if (!AUTHORIZER.equals(clazz.getName())) {
                continue;
            }
            for (JavaMethod method : clazz.getMethods()) {
                if ("require".equals(method.getName())) {
                    found++;
                }
            }
        }
        return found;
    }

    private JavaClass useCase(String simpleName) {
        for (JavaClass clazz : CLASSES) {
            if (isUseCasePackage(clazz.getPackageName()) && simpleName.equals(clazz.getSimpleName())) {
                return clazz;
            }
        }
        return null;
    }

    private static boolean isUseCasePackage(String pkg) {
        return pkg.equals(USE_CASE_PACKAGE) || pkg.endsWith(".core.usecase");
    }
}
