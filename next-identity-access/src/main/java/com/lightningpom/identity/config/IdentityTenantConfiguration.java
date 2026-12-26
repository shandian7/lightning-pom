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
package com.lightningpom.identity.config;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.identity.client.PipelineClient;
import com.lightningpom.identity.client.PipelineShareClient;
import com.lightningpom.identity.controlplane.config.LoginTenantProperties;
import com.lightningpom.identity.controlplane.config.RbacBootstrapRunner;
import com.lightningpom.identity.controlplane.config.TenantSelfServeProperties;
import com.lightningpom.identity.controlplane.security.TenantSelfServePolicy;
import com.lightningpom.identity.core.usecase.CreatePlatformTenantUseCase;
import com.lightningpom.identity.core.usecase.CreateTenantUseCase;
import com.lightningpom.identity.core.usecase.ListMenusUseCase;
import com.lightningpom.identity.core.usecase.ListOwnTenantsUseCase;
import com.lightningpom.identity.core.usecase.ListRolesUseCase;
import com.lightningpom.identity.core.usecase.ManageCrossTenantInvitesUseCase;
import com.lightningpom.identity.core.usecase.ManagePlatformAdminsUseCase;
import com.lightningpom.identity.core.usecase.ManageRolesUseCase;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.identity.core.usecase.ReadMemberRolesUseCase;
import com.lightningpom.identity.core.usecase.SelectTenantUseCase;
import com.lightningpom.identity.core.usecase.SetTenantStatusUseCase;
import com.lightningpom.identity.core.usecase.ViewPermissionsUseCase;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import java.time.Clock;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LoginTenantProperties.class, TenantSelfServeProperties.class})
public class IdentityTenantConfiguration {

    /**
     * The tenant a session stands in is chosen by the person who owns it, and both halves of that are use
     * cases rather than controller code: what the memberships are, and whether entering a tenant is allowed,
     * are questions the core answers with the caller's own identity in hand.
     */
    @Bean
    ListOwnTenantsUseCase listOwnTenantsUseCase(UserStore users, TenantStore tenants) {
        return new ListOwnTenantsUseCase(users, tenants);
    }

    @Bean
    SelectTenantUseCase selectTenantUseCase(
            UserStore users, TenantStore tenants, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new SelectTenantUseCase(users, tenants, audit, unitOfWork);
    }

    @Bean
    RbacBootstrap rbacBootstrap(RbacBootstrapStore store) {
        return new RbacBootstrap(store);
    }

    @Bean
    ViewPermissionsUseCase viewPermissionsUseCase(PermissionResolver resolver) {
        return new ViewPermissionsUseCase(resolver);
    }

    @Bean
    ListRolesUseCase listRolesUseCase(RoleStore roles) {
        return new ListRolesUseCase(roles);
    }

    @Bean
    ListMenusUseCase listMenusUseCase() {
        return new ListMenusUseCase();
    }

    @Bean
    CreatePlatformTenantUseCase createPlatformTenantUseCase(
            TenantStore tenants,
            UserStore users,
            RbacBootstrap rbacBootstrap,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PlatformAdminStore admins) {
        return new CreatePlatformTenantUseCase(tenants, users, rbacBootstrap, audit, unitOfWork, admins);
    }

    @Bean
    SetTenantStatusUseCase setTenantStatusUseCase(
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PlatformAdminStore admins,
            TerminalSessionCloser terminals,
            SessionRegistry sessions,
            AgentSessionCloser agentSessions) {
        return new SetTenantStatusUseCase(tenants, audit, unitOfWork, admins, terminals, sessions, agentSessions);
    }

    /** Self-service tenant creation: the switch and ceiling the rail's create door obeys; the platform
     *  channel founds tenants without either limit. */
    @Bean
    TenantSelfServePolicy tenantSelfServePolicy(TenantSelfServeProperties properties, TenantStore tenants) {
        return new TenantSelfServePolicy(properties, tenants);
    }

    @Bean
    ManagePlatformAdminsUseCase managePlatformAdminsUseCase(
            PlatformAdminStore admins, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ManagePlatformAdminsUseCase(admins, audit, unitOfWork);
    }

    @Bean
    ReadMemberRolesUseCase readMemberRolesUseCase(RoleStore roles, UserStore users) {
        return new ReadMemberRolesUseCase(roles, users);
    }

    @Bean
    ManageRolesUseCase manageRolesUseCase(
            RoleWriteStore roles,
            RoleStore definitions,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            ResourceDirectory resources) {
        return new ManageRolesUseCase(roles, definitions, audit, unitOfWork, sessions, resources);
    }

    @Bean
    @ConditionalOnProperty(name = "lightningpom.rbac.bootstrap", havingValue = "true", matchIfMissing = true)
    @Order(StartupPhases.SEED_RBAC)
    ApplicationRunner rbacBootstrapRunner(RbacBootstrap bootstrap, Clock clock) {
        return new RbacBootstrapRunner(bootstrap, clock);
    }

    @Bean
    CreateTenantUseCase createTenantUseCase(
            TenantStore tenants,
            UserStore users,
            RbacBootstrap rbacBootstrap,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new CreateTenantUseCase(tenants, users, rbacBootstrap, audit, unitOfWork);
    }

    /**
     * The pipeline feature gates, read once from the same deployment properties the pipeline service uses.
     * Cross-tenant invite redemption consults the same flags, so identity must see the same answers.
     */
    @Bean
    PipelineFeatures pipelineFeatures(Environment environment) {
        return new PipelineFeatures(
                enabled(environment, "orchestration"),
                enabled(environment, "dag"),
                enabled(environment, "joins"),
                enabled(environment, "conditions"),
                enabled(environment, "matrix"),
                enabled(environment, "loops"),
                enabled(environment, "subpipelines"),
                enabled(environment, "chains"),
                enabled(environment, "cross-tenant"),
                enabled(environment, "cross-tenant.templates"),
                enabled(environment, "graph-editor"));
    }

    private static boolean enabled(Environment environment, String capability) {
        return Boolean.parseBoolean(
                environment.getProperty("lightningpom.pipeline." + capability + ".enabled", "false"));
    }

    /** Cross-tenant invites redeem through the pipeline service's internal doors, never its tables. */
    @Bean
    ManageCrossTenantInvitesUseCase manageCrossTenantInvitesUseCase(
            CrossTenantInviteStore invites,
            PipelineClient pipelines,
            PipelineShareClient shares,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SagaCoordinator saga) {
        return new ManageCrossTenantInvitesUseCase(invites, pipelines, shares, features, audit, unitOfWork, saga);
    }
}
