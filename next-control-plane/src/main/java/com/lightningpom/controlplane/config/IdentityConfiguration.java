package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.security.Argon2PasswordHasher;
import com.lightningpom.controlplane.security.BootstrapAdminRunner;
import com.lightningpom.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.controlplane.security.OidcMfaGuard;
import com.lightningpom.controlplane.security.PasswordRotationGuard;
import com.lightningpom.controlplane.security.TenantSelfServePolicy;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.AcceptInvitationUseCase;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.BootstrapAdminAccount;
import com.lightningpom.core.identity.LocalAuthentication;
import com.lightningpom.core.identity.OperatorDisplayNameUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserDirectory;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.core.usecase.ChangePasswordUseCase;
import com.lightningpom.core.usecase.CreateInvitationUseCase;
import com.lightningpom.core.usecase.CreatePlatformTenantUseCase;
import com.lightningpom.core.usecase.CreateTenantUseCase;
import com.lightningpom.core.usecase.CreateUserUseCase;
import com.lightningpom.core.usecase.EvictOperatorSessionUseCase;
import com.lightningpom.core.usecase.GrantMembershipUseCase;
import com.lightningpom.core.usecase.ListFormerTenantMembersUseCase;
import com.lightningpom.core.usecase.ListInvitationsUseCase;
import com.lightningpom.core.usecase.ListMenusUseCase;
import com.lightningpom.core.usecase.ListOperatorSessionsUseCase;
import com.lightningpom.core.usecase.ListOwnTenantsUseCase;
import com.lightningpom.core.usecase.ListPlatformTenantsUseCase;
import com.lightningpom.core.usecase.ListRolesUseCase;
import com.lightningpom.core.usecase.ListTenantMembersUseCase;
import com.lightningpom.core.usecase.ManagePlatformAdminsUseCase;
import com.lightningpom.core.usecase.ManageRolesUseCase;
import com.lightningpom.core.usecase.MfaStatusUseCase;
import com.lightningpom.core.usecase.RbacBootstrap;
import com.lightningpom.core.usecase.ReadMemberRolesUseCase;
import com.lightningpom.core.usecase.ReadOwnAccountTrailUseCase;
import com.lightningpom.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.core.usecase.ResetMemberPasswordUseCase;
import com.lightningpom.core.usecase.RevokeInvitationUseCase;
import com.lightningpom.core.usecase.RevokeMembershipUseCase;
import com.lightningpom.core.usecase.SelectTenantUseCase;
import com.lightningpom.core.usecase.SetAccountStatusUseCase;
import com.lightningpom.core.usecase.SetTenantStatusUseCase;
import com.lightningpom.core.usecase.ViewPermissionsUseCase;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Who the operators are and what they may do to each other: the password hasher both the sign-in and
 * the account routes share, the bootstrap account a fresh deployment stands up first, and the use
 * cases that decide tenancy, membership and credential state.
 */
@Configuration(proxyBeanMethods = false)
public class IdentityConfiguration {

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
    ListPlatformTenantsUseCase listPlatformTenantsUseCase(TenantStore tenants, PlatformAdminStore admins) {
        return new ListPlatformTenantsUseCase(tenants, admins);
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
    @Order(StartupPhases.SEED_PLATFORM_ADMIN)
    ApplicationRunner platformAdminBootstrapRunner(
            PlatformAdminStore admins, @Value("${lightningpom.platform-admin-user:}") String userId, Clock clock) {
        return new PlatformAdminBootstrapRunner(admins, userId, clock);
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

    /**
     * Registered as an interceptor rather than as another rule in the security chain, because the question it
     * answers is about the signed-in account's state, not about the request: the chain has already decided who
     * may reach a route, and this decides whether that person may do it <em>yet</em>.
     */
    @Bean
    WebMvcConfigurer passwordRotationGuard(AwaitingPasswordChangeUseCase awaiting, MfaStatusUseCase mfaStatus) {
        PasswordRotationGuard guard = new PasswordRotationGuard(awaiting);
        MfaEnrollmentGuard mfaGuard = new MfaEnrollmentGuard(mfaStatus);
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
     * The self-scoped read added in {@code T126}: same page size and walked cap as the former-members walk,
     * because both answer "what does the trail show" over one tenant's chain, and both say so with
     * {@code complete}. Since {@code T145} it reads from the newest end and keeps at most 50 own rows - the
     * bound the signed-in screen chose for rendering in {@code T139}, moved to the read so there is one bound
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
}
