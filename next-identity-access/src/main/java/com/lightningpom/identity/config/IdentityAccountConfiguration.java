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
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.identity.controlplane.security.BootstrapAdminRunner;
import com.lightningpom.identity.core.identity.AcceptInvitationUseCase;
import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import com.lightningpom.identity.core.identity.OperatorDisplayNameUseCase;
import com.lightningpom.identity.core.identity.UserDirectory;
import com.lightningpom.identity.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.identity.core.usecase.ChangePasswordUseCase;
import com.lightningpom.identity.core.usecase.CreateInvitationUseCase;
import com.lightningpom.identity.core.usecase.CreateUserUseCase;
import com.lightningpom.identity.core.usecase.EvictOperatorSessionUseCase;
import com.lightningpom.identity.core.usecase.GrantMembershipUseCase;
import com.lightningpom.identity.core.usecase.ListFormerTenantMembersUseCase;
import com.lightningpom.identity.core.usecase.ListInvitationsUseCase;
import com.lightningpom.identity.core.usecase.ListOperatorSessionsUseCase;
import com.lightningpom.identity.core.usecase.ListTenantMembersUseCase;
import com.lightningpom.identity.core.usecase.ReadOwnAccountTrailUseCase;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberPasswordUseCase;
import com.lightningpom.identity.core.usecase.RevokeInvitationUseCase;
import com.lightningpom.identity.core.usecase.RevokeMembershipUseCase;
import com.lightningpom.identity.core.usecase.SetAccountStatusUseCase;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class IdentityAccountConfiguration {

    @Bean
    BootstrapAdminAccount bootstrapAdminAccount(
            UserStore users, PasswordHasher hasher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new BootstrapAdminAccount(users, hasher, audit, unitOfWork);
    }

    @Bean
    BootstrapAdminRunner bootstrapAdminRunner(BootstrapAdminAccount bootstrap, Environment environment, Clock clock) {
        return new BootstrapAdminRunner(bootstrap, environment, clock);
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
}
