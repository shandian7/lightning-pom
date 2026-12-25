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
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.PasswordHasher;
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
import com.lightningpom.identity.controlplane.config.MfaConfiguration;
import com.lightningpom.identity.controlplane.config.OidcConfiguration;
import com.lightningpom.identity.controlplane.config.RbacBootstrapRunner;
import com.lightningpom.identity.controlplane.config.TenantSelfServeProperties;
import com.lightningpom.identity.controlplane.oidc.OidcProviderClient;
import com.lightningpom.identity.controlplane.oidc.OidcSettings;
import com.lightningpom.identity.controlplane.oidc.OidcTokenVerifier;
import com.lightningpom.identity.controlplane.security.AesGcmMfaSecretCipher;
import com.lightningpom.identity.controlplane.security.Argon2PasswordHasher;
import com.lightningpom.identity.controlplane.security.BootstrapAdminRunner;
import com.lightningpom.identity.controlplane.security.MfaCodeAttemptGuard;
import com.lightningpom.identity.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.identity.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.identity.controlplane.security.OperatorSessionLogoutHandler;
import com.lightningpom.identity.controlplane.security.PermissionContextFilter;
import com.lightningpom.identity.controlplane.security.TenantSelfServePolicy;
import com.lightningpom.identity.core.identity.AcceptInvitationUseCase;
import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import com.lightningpom.identity.core.identity.LocalAuthentication;
import com.lightningpom.identity.core.identity.OperatorDisplayNameUseCase;
import com.lightningpom.identity.core.identity.ResolveOidcLoginUseCase;
import com.lightningpom.identity.core.identity.UserDirectory;
import com.lightningpom.identity.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.identity.core.usecase.BindOidcIdentityUseCase;
import com.lightningpom.identity.core.usecase.ChangePasswordUseCase;
import com.lightningpom.identity.core.usecase.CreateInvitationUseCase;
import com.lightningpom.identity.core.usecase.CreatePlatformTenantUseCase;
import com.lightningpom.identity.core.usecase.CreateTenantUseCase;
import com.lightningpom.identity.core.usecase.CreateUserUseCase;
import com.lightningpom.identity.core.usecase.DisableMfaUseCase;
import com.lightningpom.identity.core.usecase.EvictOperatorSessionUseCase;
import com.lightningpom.identity.core.usecase.GrantMembershipUseCase;
import com.lightningpom.identity.core.usecase.ListFormerTenantMembersUseCase;
import com.lightningpom.identity.core.usecase.ListInvitationsUseCase;
import com.lightningpom.identity.core.usecase.ListMenusUseCase;
import com.lightningpom.identity.core.usecase.ListOperatorSessionsUseCase;
import com.lightningpom.identity.core.usecase.ListOwnTenantsUseCase;
import com.lightningpom.identity.core.usecase.ListRolesUseCase;
import com.lightningpom.identity.core.usecase.ListTenantMembersUseCase;
import com.lightningpom.identity.core.usecase.ManageCrossTenantInvitesUseCase;
import com.lightningpom.identity.core.usecase.ManagePlatformAdminsUseCase;
import com.lightningpom.identity.core.usecase.ManageRolesUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.identity.core.usecase.ReadMemberRolesUseCase;
import com.lightningpom.identity.core.usecase.ReadOwnAccountTrailUseCase;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberMfaUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberPasswordUseCase;
import com.lightningpom.identity.core.usecase.RevokeInvitationUseCase;
import com.lightningpom.identity.core.usecase.RevokeMembershipUseCase;
import com.lightningpom.identity.core.usecase.SelectTenantUseCase;
import com.lightningpom.identity.core.usecase.SetAccountStatusUseCase;
import com.lightningpom.identity.core.usecase.SetTenantStatusUseCase;
import com.lightningpom.identity.core.usecase.VerifyMfaLoginUseCase;
import com.lightningpom.identity.core.usecase.ViewPermissionsUseCase;
import com.lightningpom.identity.infra.jdbc.credential.JdbcCredentialRotationStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcAccountInvitationStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcMfaStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcOidcIdentityStore;
import com.lightningpom.identity.infra.jdbc.identity.JdbcOperatorSessionRegistry;
import com.lightningpom.identity.infra.jdbc.identity.JdbcSessionAccountStateStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcResourceDirectory;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleWriteStore;
import com.lightningpom.identity.infra.jdbc.invite.JdbcCrossTenantInviteStore;
import com.lightningpom.identity.infra.standalone.throttle.InMemoryLoginThrottle;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.config.SpaShellConfiguration;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import com.lightningpom.platform.controlplane.security.AccountSecurityPolicy;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenFilter;
import com.lightningpom.platform.controlplane.security.MetricsScrapeTokenFilter;
import com.lightningpom.platform.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import com.lightningpom.platform.controlplane.security.OperatorSessionFilter;
import com.lightningpom.platform.controlplane.security.PasswordRotationGuard;
import com.lightningpom.platform.controlplane.security.RequestIdFilter;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import com.lightningpom.session.SessionPaths;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LoginTenantProperties.class, TenantSelfServeProperties.class})
public class IdentityAccessConfiguration {

    @Bean
    CrossTenantInviteStore crossTenantInviteStore(JdbcTemplate jdbc) {
        return new JdbcCrossTenantInviteStore(jdbc);
    }

    /**
     * The second-factor registrations. Global like {@code app_user}: the factor belongs to the person, and login
     * reads it before a tenant is chosen.
     */
    @Bean
    MfaStore mfaStore(JdbcTemplate jdbc) {
        return new JdbcMfaStore(jdbc);
    }

    /**
     * The external identities bound to local accounts. Global for the same reason as {@code app_user}: an OIDC
     * sign-in resolves a person before a tenant is chosen, and the binding is a fact about the person rather than
     * about where they happen to work.
     */
    @Bean
    OidcIdentityStore oidcIdentityStore(JdbcTemplate jdbc) {
        return new JdbcOidcIdentityStore(jdbc);
    }

    /**
     * The session registry is shared in both deliveries: standalone has one instance and one SQLite file, and
     * a cluster needs the rows visible to every instance for an eviction to reach the one holding the session.
     * The cluster delivery shares the session itself too - {@code application-cluster.yml} selects Spring
     * Session JDBC, backed by migration V45 - so the row and the session it describes are both readable from
     * every instance, and a load balancer no longer needs affinity.
     */
    @Bean
    SessionRegistry sessionRegistry(JdbcTemplate jdbc) {
        return new JdbcOperatorSessionRegistry(jdbc);
    }

    /**
     * The request-level gates' single read: the live session row joined with the account's rotation flag and its
     * second-factor registration. It is a port of its own rather than a method on the registry or the user store
     * because it answers three questions together and its readers are the one filter and the two guards behind
     * it - see {@code OperatorSessionFilter} for why one statement replaced the three reads.
     */
    @Bean
    SessionAccountStateStore sessionAccountStateStore(JdbcTemplate jdbc) {
        return new JdbcSessionAccountStateStore(jdbc);
    }

    /**
     * Pending invitations. Shared in both deliveries for the same reason as every other store: they are rows
     * about this deployment's own state, and the accepting request is anonymous, so there is no per-instance
     * copy that could disagree with another instance's.
     */
    @Bean
    AccountInvitationStore accountInvitationStore(JdbcTemplate jdbc) {
        return new JdbcAccountInvitationStore(jdbc);
    }

    @Bean
    ResourceDirectory resourceDirectory(JdbcTemplate jdbc) {
        return new JdbcResourceDirectory(jdbc);
    }

    @Bean
    RoleStore roleStore(JdbcTemplate jdbc) {
        return new JdbcRoleStore(jdbc);
    }

    @Bean
    PlatformAdminStore platformAdminStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcPlatformAdminStore(jdbc, transactionManager);
    }

    @Bean
    RoleWriteStore roleWriteStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRoleWriteStore(jdbc, transactionManager);
    }

    @Bean
    RbacBootstrapStore rbacBootstrapStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcRbacBootstrapStore(jdbc, transactionManager);
    }

    @Bean
    CredentialRotationStore credentialRotationStore(JdbcTemplate jdbc) {
        return new JdbcCredentialRotationStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean(LoginThrottle.class)
    LoginThrottle inMemoryLoginThrottle() {
        return new InMemoryLoginThrottle();
    }

    private static final Logger oidcLog = LoggerFactory.getLogger(OidcConfiguration.class);

    @Bean
    OidcSettings oidcSettings(
            @Value("${lightningpom.oidc.issuer:}") String issuer,
            @Value("${lightningpom.oidc.client-id:}") String clientId,
            @Value("${lightningpom.oidc.client-secret:}") String clientSecret,
            @Value("${lightningpom.oidc.redirect-uri:}") String redirectUri,
            @Value("${lightningpom.oidc.display-name:SSO}") String displayName,
            @Value("${lightningpom.oidc.scopes:openid profile email}") String scopes) {
        OidcSettings settings = new OidcSettings(issuer, clientId, clientSecret, redirectUri, displayName, scopes);
        if (settings.halfConfigured()) {
            oidcLog.error(
                    "OIDC stays disabled: issuer, client-id and redirect-uri must all be set ({}). "
                            + "Password sign-in is unaffected.",
                    settings.describe());
        } else if (settings.enabled()) {
            oidcLog.info("OIDC sign-in is enabled for issuer '{}' ({})", settings.issuer(), settings.describe());
        }
        return settings;
    }

    @Bean
    OidcProviderClient oidcProviderClient(OidcSettings settings) {
        return new OidcProviderClient(settings);
    }

    @Bean
    OidcTokenVerifier oidcTokenVerifier(OidcSettings settings, OidcProviderClient provider) {
        return new OidcTokenVerifier(settings, provider);
    }

    @Bean
    ResolveOidcLoginUseCase resolveOidcLoginUseCase(
            UserStore users,
            TenantStore tenants,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new ResolveOidcLoginUseCase(users, tenants, identities, audit, unitOfWork);
    }

    /**
     * The explicit binding door. It shares the identity store and the chain with the sign-in path so a binding
     * written by either route is the same row and the same verb; the session registry is here because removing a
     * contested binding has to end what that binding already opened.
     */
    @Bean
    BindOidcIdentityUseCase bindOidcIdentityUseCase(
            UserStore users,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        return new BindOidcIdentityUseCase(users, identities, audit, unitOfWork, sessions);
    }

    @Bean
    PasswordHasher passwordHasher() {
        return new Argon2PasswordHasher();
    }

    @Bean
    LocalAuthentication localAuthentication(UserStore users, PasswordHasher hasher, TenantStore tenants) {
        return new LocalAuthentication(users, hasher, tenants);
    }

    @Bean
    BootstrapAdminAccount bootstrapAdminAccount(
            UserStore users, PasswordHasher hasher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new BootstrapAdminAccount(users, hasher, audit, unitOfWork);
    }

    @Bean
    BootstrapAdminRunner bootstrapAdminRunner(BootstrapAdminAccount bootstrap, Environment environment, Clock clock) {
        return new BootstrapAdminRunner(bootstrap, environment, clock);
    }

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

    @Bean
    GrantMembershipUseCase grantMembershipUseCase(
            UserStore users, AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        return new GrantMembershipUseCase(users, audit, unitOfWork, sessions);
    }

    /**
     * Provisioning is wired here, not folded into {@code grantMembershipUseCase}: granting a role presupposes
     * the person, and the two have different invariants to say out loud — one cannot leave a tenant with no
     * owner, the other cannot create somebody who cannot sign in.
     */
    @Bean
    AwaitingPasswordChangeUseCase awaitingPasswordChangeUseCase(UserStore users) {
        return new AwaitingPasswordChangeUseCase(users);
    }

    /** The readable name behind a UUID principal, for the surfaces that greet the operator. */
    @Bean
    OperatorDisplayNameUseCase operatorDisplayNameUseCase(UserStore users) {
        return new OperatorDisplayNameUseCase(users);
    }

    /** The same question for a whole page of rows, in one read rather than one per row. */
    @Bean
    UserDirectory userDirectory(UserStore users) {
        return new UserDirectory(users);
    }

    @Bean
    ChangePasswordUseCase changePasswordUseCase(
            UserStore users,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        return new ChangePasswordUseCase(users, hasher, audit, unitOfWork, sessions);
    }

    @Bean
    ListTenantMembersUseCase listTenantMembersUseCase(UserStore users) {
        return new ListTenantMembersUseCase(users);
    }

    /**
     * The recovery lookup, wired with the same page size and cap as {@code VerifyAuditChainUseCase} rather than
     * new numbers: both walk a tenant's chain, and two different ceilings on the same walk would be two answers
     * to "how much of the trail did you read".
     */
    @Bean
    ListFormerTenantMembersUseCase listFormerTenantMembersUseCase(UserStore users, AuditRecorder audit) {
        return new ListFormerTenantMembersUseCase(users, audit, 500, 50_000);
    }

    /**
     * The self-scoped read: same page size and walked cap as the former-members walk,
     * because both answer "what does the trail show" over one tenant's chain, and both say so with
     * {@code complete}. It reads from the newest end and keeps at most 50 own rows - the
     * bound the signed-in screen chose for rendering, moved to the read so there is one bound
     * and not two.
     */
    @Bean
    ReadOwnAccountTrailUseCase readOwnAccountTrailUseCase(AuditRecorder audit, UserStore users) {
        return new ReadOwnAccountTrailUseCase(audit, users, 500, 50_000, 50);
    }

    @Bean
    CreateUserUseCase createUserUseCase(
            UserStore users, PasswordHasher hasher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateUserUseCase(users, hasher, audit, unitOfWork);
    }

    /**
     * The invitation routes, wired next to the account creation they replace for most new people. The accepting
     * use case takes no {@code Principal} on purpose - it is the one identity write reachable before anybody is
     * signed in - so it is wired here rather than anywhere that assumes a caller.
     */
    @Bean
    CreateInvitationUseCase createInvitationUseCase(
            UserStore users, AccountInvitationStore invitations, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateInvitationUseCase(users, invitations, audit, unitOfWork);
    }

    @Bean
    ListInvitationsUseCase listInvitationsUseCase(AccountInvitationStore invitations) {
        return new ListInvitationsUseCase(invitations);
    }

    @Bean
    RevokeInvitationUseCase revokeInvitationUseCase(
            AccountInvitationStore invitations, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RevokeInvitationUseCase(invitations, audit, unitOfWork);
    }

    @Bean
    AcceptInvitationUseCase acceptInvitationUseCase(
            UserStore users,
            AccountInvitationStore invitations,
            TenantStore tenants,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new AcceptInvitationUseCase(users, invitations, tenants, hasher, audit, unitOfWork);
    }

    /**
     * Wired next to the route that creates accounts, and deliberately <em>not</em> added to
     * {@code PasswordRotationGuard}'s allow-list. Handing out passwords is not something an account whose own
     * secret is still somebody else's should be able to do: the gate is the reason the reset exists, so an
     * exempt reset would let an unrotated administrator widen the exact state it is supposed to close.
     */
    @Bean
    ResetMemberPasswordUseCase resetMemberPasswordUseCase(
            UserStore users,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        return new ResetMemberPasswordUseCase(users, hasher, audit, unitOfWork, sessions, admins);
    }

    /**
     * The other route that reaches past the caller's own account, wired with the same two dependencies and for
     * the same reason: no hashing here, because a status write must not touch the credential — see the use case
     * on why reinstating is not a way to walk somebody through the rotation gate.
     */
    @Bean
    SetAccountStatusUseCase setAccountStatusUseCase(
            UserStore users,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        return new SetAccountStatusUseCase(users, audit, unitOfWork, sessions, admins);
    }

    /**
     * The other half of "who holds what here", wired separately because the two directions state different
     * invariants: adding cannot shrink a membership, removing cannot empty a tenant of owners.
     */
    @Bean
    RevokeMembershipUseCase revokeMembershipUseCase(
            UserStore users, AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        return new RevokeMembershipUseCase(users, audit, unitOfWork, sessions);
    }

    @Bean
    RecordOperatorLoginUseCase recordOperatorLoginUseCase(
            AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        return new RecordOperatorLoginUseCase(audit, unitOfWork, sessions);
    }

    /**
     * The online roster and the one write that ends a row. Both are OWNER-only through the action table; the
     * list is the same kind of read as the member roster, and eviction is the write half of the same judgement.
     */
    @Bean
    ListOperatorSessionsUseCase listOperatorSessionsUseCase(SessionRegistry sessions) {
        return new ListOperatorSessionsUseCase(sessions);
    }

    @Bean
    EvictOperatorSessionUseCase evictOperatorSessionUseCase(
            SessionRegistry sessions, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new EvictOperatorSessionUseCase(sessions, audit, unitOfWork);
    }

    private static final Logger mfaLog = LoggerFactory.getLogger(MfaConfiguration.class);

    @Bean
    MfaSecretCipher mfaSecretCipher(@Value("${lightningpom.mfa.key:}") String base64Key) {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(base64Key);
        if (!cipher.available()) {
            mfaLog.error(
                    "MFA is not usable on this deployment: {}. Sign-in for an account without a second factor"
                            + " still works, but enrollment and every enrolled account will be refused with"
                            + " MFA_UNAVAILABLE until the key is set.",
                    cipher.problem());
        }
        return cipher;
    }

    /**
     * Enrollment is optional by default. A deployment may explicitly require OWNER/OPERATOR enrollment, but the
     * default product policy challenges only accounts that enabled a confirmed factor themselves.
     */
    @Bean
    MfaStatusUseCase mfaStatusUseCase(
            MfaStore store, @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        if (enforceRequiredRoles) {
            mfaLog.warn("MFA role enforcement is ENABLED (lightningpom.mfa.enforce-required-roles=true): OWNER and"
                    + " OPERATOR accounts without a second factor will be confined to enrollment routes.");
        }
        return new MfaStatusUseCase(store, enforceRequiredRoles);
    }

    /**
     * The two request-level account gates, fed by the same stores the usecases read. The guards themselves live in
     * the platform starter now because the access gateway enforces the same two rules at the edge; identity keeps
     * ownership of the policy's inputs.
     */
    @Bean
    AccountSecurityPolicy accountSecurityPolicy(
            UserStore users,
            MfaStore store,
            @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        return new AccountSecurityPolicy(enforceRequiredRoles, users, store);
    }

    @Bean
    MfaCodeAttemptGuard mfaCodeAttemptGuard(LoginThrottle throttle, Clock clock) {
        return new MfaCodeAttemptGuard(throttle, clock);
    }

    @Bean
    DisableMfaUseCase disableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users,
            @Value("${lightningpom.mfa.enforce-required-roles:false}") boolean enforceRequiredRoles) {
        return new DisableMfaUseCase(store, cipher, audit, unitOfWork, sessions, users, enforceRequiredRoles);
    }

    @Bean
    ResetMemberMfaUseCase resetMemberMfaUseCase(
            UserStore users,
            MfaStore store,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        return new ResetMemberMfaUseCase(users, store, audit, unitOfWork, sessions, admins);
    }

    @Bean
    VerifyMfaLoginUseCase verifyMfaLoginUseCase(MfaStore store, MfaSecretCipher cipher) {
        return new VerifyMfaLoginUseCase(store, cipher);
    }

    @Bean
    AuthenticationProvider operatorAuthenticationProvider(
            LocalAuthentication local, LoginThrottle throttle, VerifyMfaLoginUseCase mfa, Clock clock) {
        return new OperatorAuthenticationProvider(local, throttle, mfa, clock);
    }

    /**
     * The one place password login and the OIDC callback turn a proved identity into a live session. Both routes
     * used to be the only thing that knew these five steps, and two copies of "signed in" is how one of them
     * eventually forgets the registry or the audit row.
     */
    @Bean
    OperatorSessionEstablisher operatorSessionEstablisher(
            SecurityContextRepository contextRepository, RecordOperatorLoginUseCase recordLogin, Clock clock) {
        return new OperatorSessionEstablisher(contextRepository, recordLogin, clock);
    }

    /**
     * CSRF stays on Spring Security's default (session token via {@code X-CSRF-TOKEN} or {@code _csrf});
     * {@code GET /api/v1/csrf} materializes it. The cookie-based SPA recipe was rejected:
     * {@code CookieCsrfTokenRepository.withHttpOnlyFalse()} still produced a session token and no
     * {@code Set-Cookie}; revisit when the UI decides whether it is same-origin or served from another host.
     */
    @Bean
    SecurityFilterChain operatorApiFilterChain(
            HttpSecurity http,
            SecurityContextRepository contextRepository,
            ErrorContractHandlers errorContract,
            SessionRegistry sessions,
            SessionAccountStateStore accountStates,
            PermissionResolver permissions,
            TenantStore tenants,
            @Value("${lightningpom.metrics.token:}") String metricsToken,
            Clock clock,
            @Value("${lightningpom.internal.token:}") String internalToken,
            @Value("${lightningpom.internal.previous-token:}") String previousInternalToken)
            throws Exception {
        RequestMatcher agentSession = PathPatternRequestMatcher.pathPattern(SessionPaths.AGENT_SESSION);
        // A never-enrolled machine has no session for a CSRF token and nothing to forge: its code is spent once.
        RequestMatcher agentEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.AGENT_ENROLLMENT);
        // The runner's door is the same shape: nothing to forge, its one-time code spent exactly once.
        RequestMatcher runnerEnrollment =
                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, SessionPaths.RUNNER_ENROLLMENT);

        // Before AuthorizationFilter on purpose: the login, logout and CSRF endpoints have already been served
        // by the earlier filters, so a browser whose session was evicted can still sign in again. The filter
        // clears the context and continues; the existing entry point turns the protected request into the
        // project's 401 body. Constructed here rather than declared as a bean: a Filter bean would also be
        // registered in the servlet container's own chain, and OncePerRequestFilter would then skip this one.
        // It takes the account-state store because one statement now answers the liveness check and the two
        // account gates behind it; the guards read that attached answer instead of issuing their own reads.
        OperatorSessionFilter sessionFilter = new OperatorSessionFilter(sessions, accountStates, clock);
        OperatorSessionLogoutHandler logoutHandler = new OperatorSessionLogoutHandler(sessions);
        PermissionContextFilter permissionContextFilter = new PermissionContextFilter(permissions, tenants);

        http.addFilterBefore(
                        new InternalServiceTokenFilter(internalToken, previousInternalToken, errorContract),
                        AuthorizationFilter.class)
                .addFilterBefore(new RequestIdFilter(), SecurityContextHolderFilter.class)
                .addFilterBefore(new MetricsScrapeTokenFilter(metricsToken), AuthorizationFilter.class)
                .addFilterBefore(sessionFilter, AuthorizationFilter.class)
                .addFilterAfter(permissionContextFilter, OperatorSessionFilter.class)
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(registry -> registry
                        // The process's own read side. The probe has to answer a monitor that has no session,
                        // so the health read is the one anonymous management route; everything else under
                        // /actuator/ needs a signed-in operator (the exposure itself is narrowed to health
                        // and metrics in application.yml, so this is a second lock rather than the only one).
                        // These two rules must stay before SHELL_MATCHER: that matcher permits every GET
                        // outside /api/, which would otherwise open the whole actuator surface.
                        .requestMatchers(HttpMethod.GET, "/actuator/health")
                        .permitAll()
                        .requestMatchers("/actuator", "/actuator/**")
                        .authenticated()
                        // The interface shell and its bundle: a user has to be able to load the page that
                        // asks them to sign in. The rule is "GET, and not under /api/", which is what keeps
                        // every API answer behind the authentication that already governs it - the shell
                        // never opens a route, it only serves the frontend's own paths.
                        .requestMatchers(SpaShellConfiguration.SHELL_MATCHER)
                        .permitAll()
                        .requestMatchers(agentSession)
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/csrf")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/login/tenants",
                                "/api/v1/oidc/status",
                                "/api/v1/oidc/authorize",
                                "/api/v1/oidc/callback")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/login", "/api/v1/logout")
                        .permitAll()
                        .requestMatchers(agentEnrollment)
                        .permitAll()
                        .requestMatchers(runnerEnrollment)
                        .permitAll()
                        // Accepting an invitation is the second door for somebody who is not anybody yet: the
                        // body carries only the minted secret and the password they are choosing, exactly like
                        // the login body carries credentials and nothing else. CSRF still applies; a client
                        // gets its token from /api/v1/csrf the same way the sign-in card does.
                        .requestMatchers(HttpMethod.POST, "/api/v1/invitations/accept")
                        .permitAll()
                        // A forge has no session: the hook proves itself with the secret its own row holds, and
                        // the route is one segment wide so the configuration id is the only thing it can name.
                        .requestMatchers(HttpMethod.POST, "/api/v1/build-hooks/*")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/pipeline-hooks/*")
                        .permitAll()
                        // A script trigger has no session either: the bearer token is the credential,
                        // and the row it resolves to decides the script, the machine and the parameters. The
                        // path is fixed rather than a variable because there is nothing else to name.
                        .requestMatchers(HttpMethod.POST, "/api/v1/script-triggers/run")
                        .permitAll()
                        // A build trigger has no session either (P2#17): a CI job carries the bearer token,
                        // and the row it resolves to names exactly one configuration.
                        .requestMatchers(HttpMethod.POST, "/api/v1/build-triggers/run")
                        .permitAll()
                        // The services' own door: another service asks here with its own authority and no browser
                        // session. These routes are inside the cluster network and are never published at the
                        // edge - the same assumption the platform's other services already make.
                        .requestMatchers("/internal/**")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                // The services' own door: a service-to-service call carries the calling service's authority and no
                // browser token, so CSRF does not apply. These routes are inside the cluster network and are never
                // published at the edge - the same assumption every other internal caller already makes.
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        PathPatternRequestMatcher.pathPattern("/internal/**"),
                        agentSession,
                        agentEnrollment,
                        runnerEnrollment,
                        request -> {
                            var uri = request.getRequestURI();
                            return "POST".equals(request.getMethod())
                                    && (uri.startsWith("/api/v1/build-hooks/")
                                            || uri.startsWith("/api/v1/pipeline-hooks/")
                                            || "/api/v1/script-triggers/run".equals(uri)
                                            || "/api/v1/build-triggers/run".equals(uri)
                                            || "/api/v1/mcp".equals(uri));
                        }))
                // A 302 to a login page belongs to a server-rendered UI. This console is a same-origin SPA:
                // it already knows it signed out, and a redirect would be a second answer with a body that
                // is not JSON. 204 says the session is gone and nothing else needs to be fetched.
                .logout(logout -> logout.logoutUrl("/api/v1/logout")
                        .invalidateHttpSession(true)
                        // Runs before the default handler invalidates the session, which is what lets it read
                        // the registry token out of the session one last time.
                        .addLogoutHandler(logoutHandler)
                        .logoutSuccessHandler((request, response, authentication) ->
                                response.setStatus(HttpStatus.NO_CONTENT.value())))
                .exceptionHandling(handling -> handling
                        // Both answers the chain gives on its own now go through ErrorContractHandlers
                        // instead of the status-only default: docs/API.md promises one error shape, and
                        // 401 / 403 were the two places that did not keep it (measured by starting the
                        // packaged control plane). Dropping HttpStatusEntryPoint is deliberate - a bare
                        // status leaves a client with nothing to render on the first request its own
                        // screen makes.
                        .authenticationEntryPoint(errorContract)
                        .accessDeniedHandler(errorContract));

        return http.build();
    }

    /**
     * Registered as an interceptor rather than as another rule in the security chain, because the question it
     * answers is about the signed-in account's state, not about the request: the chain has already decided who
     * may reach a route, and this decides whether that person may do it <em>yet</em>.
     */
    @Bean
    WebMvcConfigurer passwordRotationGuard(AccountSecurityPolicy accounts) {
        PasswordRotationGuard guard = new PasswordRotationGuard(accounts);
        MfaEnrollmentGuard mfaGuard = new MfaEnrollmentGuard(accounts);
        OidcMfaGuard oidcMfaGuard = new OidcMfaGuard();
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(guard).order(10);
                registry.addInterceptor(mfaGuard).order(20);
                // After the other two on purpose: an account that owes a password change sees that screen first,
                // and the OIDC session's unfinished second factor comes after the account can act at all.
                registry.addInterceptor(oidcMfaGuard).order(30);
            }
        };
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
