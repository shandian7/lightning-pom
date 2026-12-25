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
package com.lightningpom.identity.core.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditActions;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Turns a verified external identity into the caller a session is opened for.
 *
 * <p>Resolution has two layers on purpose. A bound subject is answered by the binding table alone, so an issuer's
 * mutable claims cannot move a person to another account. The claims are consulted only on the first sign-in, and
 * only one claim is consulted: an email the issuer marked verified, matched exactly against the global login name.
 * {@code preferred_username} is deliberately <em>not</em> a matching input - the OIDC specification calls it
 * mutable and non-unique, and the issuers this platform targets let a person choose it. Matching it would let
 * whoever sets their username to {@code admin} claim an account that has never completed an external sign-in,
 * which is account takeover with one form field. There is also no "strip the domain" or "try the local part" step:
 * a guess is how one person's address becomes another person's login.
 *
 * <p><b>Privileged accounts are never bound from a claim.</b> A verified email is evidence that the issuer controls
 * the mailbox, not that the local person does; a recycled address would otherwise hand out OWNER. An account that
 * holds OWNER or OPERATOR in <em>any</em> tenant therefore has to be bound explicitly by its owner through
 * {@code POST /api/v1/me/oidc-bind}, which proves the local account first and the external one second. The refusal
 * is the same {@code NO_LOCAL_ACCOUNT} every other miss answers, so it does not disclose that a privileged account
 * exists behind the name.
 *
 * <p>Nothing is auto-provisioned. A person who has no local account is refused, and an OWNER has to create one
 * before the external sign-in can succeed; the same rule the roadmap fixed for this milestone.
 *
 * <p>The tenant is the first ACTIVE membership in the order {@link UserStore#membershipsOf} promises. A person in
 * several tenants enters one of them and uses the existing tenant switcher; suspended memberships are never opened.
 */
public final class ResolveOidcLoginUseCase {

    private final UserStore users;
    private final TenantStore tenants;
    private final OidcIdentityStore identities;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ResolveOidcLoginUseCase(
            UserStore users,
            TenantStore tenants,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.users = Objects.requireNonNull(users, "users");
        this.tenants = Objects.requireNonNull(tenants, "tenants");
        this.identities = Objects.requireNonNull(identities, "identities");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public Result resolve(OidcIdentity identity, Instant now) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(now, "now");

        Optional<UUID> bound = identities.findUserId(identity.issuer(), identity.subject());
        UserAccount account;
        if (bound.isPresent()) {
            account = users.findById(bound.get())
                    .orElseThrow(
                            () -> new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT));
        } else {
            account = matchByClaim(identity)
                    .orElseThrow(
                            () -> new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT));
            // Read before the binding is written: the decision is about every tenant the account holds a
            // privileged role in, not about the tenant this sign-in happens to open.
            if (privileged(users.membershipsOf(account.id()))) {
                throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT);
            }
        }

        if (!account.isActive()) {
            throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.DISABLED);
        }

        List<UserStore.Membership> memberships = users.membershipsOf(account.id());
        if (memberships.isEmpty()) {
            throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_TENANT);
        }
        UserStore.Membership home = memberships.stream()
                .filter(membership -> tenants.statusOf(membership.tenant()) == TenantStatus.ACTIVE)
                .findFirst()
                .orElseThrow(() -> new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_TENANT));

        boolean newlyBound = bound.isEmpty() && bind(account, identity, home.tenant(), now);
        identities.recordLogin(account.id(), identity.issuer(), identity.subject(), identity.email(), now);

        return new Result(new Principal(account.id().toString(), home.tenant(), home.roles()), newlyBound);
    }

    /** OWNER or OPERATOR anywhere makes the account too valuable to hand to a claim. */
    private static boolean privileged(List<UserStore.Membership> memberships) {
        return memberships.stream()
                .anyMatch(membership -> membership.roles().contains(Role.OWNER)
                        || membership.roles().contains(Role.OPERATOR));
    }

    /**
     * The first sign-in's matching rule: a verified email only. {@code preferred_username} is not consulted - see
     * the class note. A match is final even when the account is disabled: falling through would let a suspended
     * account be bypassed by another claim that happens to name somebody else.
     */
    private Optional<UserAccount> matchByClaim(OidcIdentity identity) {
        if (identity.emailVerified()
                && identity.email() != null
                && !identity.email().isBlank()) {
            return users.findByLogin(identity.email());
        }
        return Optional.empty();
    }

    /**
     * Writes the binding and its chain row in one unit of work. A uniqueness refusal is read back rather than
     * guessed: the same subject racing to the same account is success, anything else is the conflict this method
     * refuses to resolve by rebinding.
     */
    private boolean bind(UserAccount account, OidcIdentity identity, TenantId tenant, Instant now) {
        AtomicBoolean written = new AtomicBoolean(false);
        unitOfWork.run(() -> {
            if (!identities.bindIfAbsent(account.id(), identity.issuer(), identity.subject(), identity.email(), now)) {
                Optional<UUID> raced = identities.findUserId(identity.issuer(), identity.subject());
                if (raced.isEmpty() || !raced.get().equals(account.id())) {
                    throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.BINDING_CONFLICT);
                }
                return null;
            }
            written.set(true);
            audit.append(AuditEvent.of(
                    tenant,
                    account.id().toString(),
                    AuditActions.OIDC_BIND,
                    AuditTargets.USER + account.id(),
                    AuditDetails.of("issuer", identity.issuer(), "subject", identity.subject()),
                    now));
            return null;
        });
        return written.get();
    }

    /**
     * The caller and whether this sign-in created the binding. The second value is reported so the transport can
     * say in its log whether a person was matched or a new binding was made, without pretending that fact changes
     * the session.
     */
    public record Result(Principal principal, boolean newlyBound) {}
}
