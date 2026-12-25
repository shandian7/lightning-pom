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
package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoleBasedAuthorizerTest {

    private final TenantId tenant = TenantId.STANDALONE;
    private final TenantId elsewhere = new TenantId(UUID.randomUUID());

    private static Principal with(TenantId tenant, Role... roles) {
        return new Principal("u-" + roles[0], tenant, Set.of(roles));
    }

    @Test
    void anOwnerMayMintAnEnrollmentCode() {
        assertDoesNotThrow(
                () -> RoleBasedAuthorizer.require(with(tenant, Role.OWNER), Action.CREATE_ENROLLMENT_CODE, tenant));
    }

    @Test
    void anObserverMayNotMintAnEnrollmentCode() {
        AuthorizationException failure = assertThrows(
                AuthorizationException.class,
                () -> RoleBasedAuthorizer.require(with(tenant, Role.OBSERVER), Action.CREATE_ENROLLMENT_CODE, tenant));

        assertTrue(failure.getMessage().contains(Action.CREATE_ENROLLMENT_CODE.name()), failure.getMessage());
    }

    @Test
    void anOperatorMayDispatchButNotRevoke() {
        Principal operator = with(tenant, Role.OPERATOR);

        assertDoesNotThrow(() -> RoleBasedAuthorizer.require(operator, Action.DISPATCH_COMMAND, tenant));
        assertThrows(
                AuthorizationException.class, () -> RoleBasedAuthorizer.require(operator, Action.REVOKE_AGENT, tenant));
    }

    /**
     * Both directions of a file transfer are operator work. An observer reads the platform's own records;
     * taking a customer's bytes out of their machine, or putting bytes into it, is not that.
     */
    @Test
    void movingAFileEitherWayIsOperatorWorkNotObserverWork() {
        Principal operator = with(tenant, Role.OPERATOR);
        Principal observer = with(tenant, Role.OBSERVER);

        for (Action transfer : new Action[] {Action.PUSH_FILE, Action.PULL_FILE}) {
            assertDoesNotThrow(() -> RoleBasedAuthorizer.require(operator, transfer, tenant));
            AuthorizationException failure = assertThrows(
                    AuthorizationException.class, () -> RoleBasedAuthorizer.require(observer, transfer, tenant));
            assertTrue(failure.getMessage().contains(transfer.name()), failure.getMessage());
        }
    }

    /**
     * The one way an ungranted action can slip in: somebody adds an enum constant, the map has no entry,
     * default deny refuses it, and the build stays green while a feature silently does nothing. This test
     * makes that a failure instead — adding an Action means deciding who may do it.
     */
    @Test
    void everyActionInTheEnumIsGrantedToTheTenantAdministrator() {
        Principal owner = with(tenant, Role.OWNER);

        for (Action action : Action.tenantOnly()) {
            assertDoesNotThrow(
                    () -> RoleBasedAuthorizer.require(owner, action, tenant),
                    action + " has no grant in RoleBasedAuthorizer");
        }
    }

    @Test
    void everyRoleMayReadAuditSoIncidentsRemainInvestigable() {
        for (Role role : Role.values()) {
            assertDoesNotThrow(() -> RoleBasedAuthorizer.require(with(tenant, role), Action.READ_AUDIT, tenant));
        }
    }

    /**
     * A role check alone is not enough: an OWNER of tenant A must not act on tenant B's resources.
     */
    @Test
    void aCrossTenantRequestIsDeniedEvenForAnOwner() {
        AuthorizationException failure = assertThrows(
                AuthorizationException.class,
                () -> RoleBasedAuthorizer.require(with(tenant, Role.OWNER), Action.DISPATCH_COMMAND, elsewhere));

        assertTrue(failure.getMessage().contains("outside tenant"), failure.getMessage());
    }

    @Test
    void platformActionsAreAuthorizedByThePlatformAdministratorFlagAlone() {
        Principal owner = with(tenant, Role.OWNER);
        PermissionSnapshot admin = new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), true, List.of());
        PermissionSnapshot tenantGrant = new PermissionSnapshot(
                Set.of(Action.MANAGE_AI_PROVIDERS), Set.of(), Set.of(), Map.of(), false, List.of());

        PermissionContext.runWith(
                admin,
                () -> assertDoesNotThrow(
                        () -> RoleBasedAuthorizer.require(owner, Action.MANAGE_AI_PROVIDERS, elsewhere)));
        PermissionContext.runWith(
                tenantGrant,
                () -> assertThrows(
                        AuthorizationException.class,
                        () -> RoleBasedAuthorizer.require(owner, Action.MANAGE_AI_PROVIDERS, tenant)));
    }

    @Test
    void aPrincipalWithNoRolesIsDeniedEverything() {
        Principal nobody = new Principal("u-none", tenant, Set.of());

        for (Action action : Action.tenantOnly()) {
            assertThrows(AuthorizationException.class, () -> RoleBasedAuthorizer.require(nobody, action, tenant));
        }
    }

    /**
     * The whole grant table, pinned cell by cell.
     *
     * <p>The tests above each check one judgement, which is enough to catch a narrowing — take OBSERVER away
     * from a read and a route test reddens. They are not enough to catch the direction that actually hurts:
     * <em>adding</em> a role to an action. Grant OBSERVER the membership roster and every existing denial still
     * passes, because each one denies a different pair; the only test that would have noticed is one that knows
     * what every cell is supposed to say. So this test says it, for every action and all 3 roles, and a
     * widening has to delete a denial here before the build agrees to it.
     *
     * <p>The table is written from {@link RoleBasedAuthorizer}'s grants, not from the prose: reading the map back
     * into the test would only prove the test can read.
     */
    @Test
    void theGrantMatrixIsExactlyThisTable() {
        for (Action action : Action.tenantOnly()) {
            Set<Role> granted = GRANTED.get(action);
            assertTrue(granted != null && !granted.isEmpty(), action + " is missing from the expected matrix");

            for (Role role : Role.values()) {
                Principal caller = with(tenant, role);
                if (granted.contains(role)) {
                    assertDoesNotThrow(
                            () -> RoleBasedAuthorizer.require(caller, action, tenant),
                            () -> role + " should still be allowed to " + action + ", which the matrix says it is");
                } else {
                    AuthorizationException failure = assertThrows(
                            AuthorizationException.class,
                            () -> RoleBasedAuthorizer.require(caller, action, tenant),
                            () -> role + " was allowed to " + action + ", which is not in the matrix");
                    assertTrue(
                            failure.getMessage().contains(action.name()),
                            "a refusal has to name the action the caller lacks, and it said: " + failure.getMessage());
                }
            }
        }
    }

    /** Who may do what, as of 2026-11-04. Adding a role here is a decision, not a side effect. */
    private static final Map<Action, Set<Role>> GRANTED = Map.ofEntries(
            Map.entry(Action.CREATE_ENROLLMENT_CODE, Set.of(Role.OWNER)),
            Map.entry(Action.REVOKE_AGENT, Set.of(Role.OWNER)),
            Map.entry(Action.DISPATCH_COMMAND, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.COMMAND_ENVIRONMENT, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.ABORT_COMMAND, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.PUSH_FILE, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.PULL_FILE, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.CANCEL_TRANSFER, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.READ_TRANSFERS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.READ_COMMANDS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.READ_AUDIT, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.READ_AGENTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_AGENT_LABELS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.READ_DOCKER, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_DOCKER, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_DOCKER_REGISTRY, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_DOCKER_SWARM_SERVICE, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_DOCKER_SWARM_CLUSTER, Set.of(Role.OWNER)),
            Map.entry(Action.READ_ASSETS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_ASSETS, Set.of(Role.OWNER)),
            Map.entry(Action.READ_SCRIPTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_SCRIPTS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.READ_FILES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_FILES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.OPEN_TERMINAL, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_MEMBERSHIP, Set.of(Role.OWNER)),
            Map.entry(Action.READ_MEMBERSHIP, Set.of(Role.OWNER)),
            Map.entry(Action.CREATE_TENANT, Set.of(Role.OWNER)),
            Map.entry(Action.PROVISION_USER, Set.of(Role.OWNER)),
            Map.entry(Action.RESET_MEMBER_PASSWORD, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_USER_STATUS, Set.of(Role.OWNER)),
            Map.entry(Action.READ_SESSIONS, Set.of(Role.OWNER)),
            Map.entry(Action.EVICT_SESSION, Set.of(Role.OWNER)),
            Map.entry(Action.RESET_MEMBER_MFA, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_IDENTITIES, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_INVITATIONS, Set.of(Role.OWNER)),
            Map.entry(Action.READ_BUILDS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_BUILD_REPOSITORY, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_BUILDS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_RELEASE_ROLLBACK, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_SERVICES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_TENANT_VARIABLES, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_KB, Set.of(Role.OWNER)),
            Map.entry(Action.USE_KB_SEARCH, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_MCP_CLIENTS, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_MCP_SERVERS, Set.of(Role.OWNER)),
            Map.entry(Action.USE_EXTERNAL_MCP, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.USE_AI_CHAT, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_TENANT_AI_MODELS, Set.of(Role.OWNER)),
            Map.entry(Action.READ_ALERTS, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.MANAGE_ALERTS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_ALERT_CHANNELS, Set.of(Role.OWNER)),
            Map.entry(Action.READ_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER)),
            Map.entry(Action.READ_PIPELINE_DETAILS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_PIPELINES, Set.of(Role.OWNER)),
            Map.entry(Action.RUN_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.CANCEL_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_PIPELINE_CHAINS, Set.of(Role.OWNER)),
            Map.entry(Action.APPROVE_PIPELINES, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_PIPELINE_TRIGGERS, Set.of(Role.OWNER, Role.OPERATOR)),
            Map.entry(Action.MANAGE_PIPELINE_GRANTS, Set.of(Role.OWNER)),
            Map.entry(Action.MANAGE_PIPELINE_TEMPLATES, Set.of(Role.OWNER)));
}
