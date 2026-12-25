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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Creates the next local account, which is the step every multi-person deployment needs and the delivery
 * surface did not have.
 *
 * <p>Everything else about getting a person into the system existed: {@code UserStore.save} writes the row,
 * {@code GrantMembershipUseCase} adds roles in other tenants, {@code LocalAuthentication} signs them in. What
 * was missing is a caller for {@code save} — its only production invoker was the bootstrap runner, which fires
 * exactly once on an empty install and refuses afterwards. So "add a person to this tenant" was a promise the
 * REST surface could keep only for the one account the operator already had.
 *
 * <p>An account is created <em>with</em> a role in the caller's tenant rather than as a bare identity, because
 * a bare identity cannot sign in: authentication resolves roles for a tenant and refuses an empty set. Leaving
 * the two steps apart would produce a row that exists and a person who cannot arrive — and the shape of that
 * defect is one the old product knew well.
 *
 * <p>The login name is not checked for existence before the insert. The unique index is the only answer worth
 * trusting (a pre-check races anything that commits in between), and the caller here is a tenant OWNER
 * provisioning a colleague, for whom "that name is taken" is the actionable message rather than an
 * enumeration risk: accounts are global, so a stranger could not learn anything about a tenant they cannot
 * reach, and a duplicate name is something the caller had to be told to be able to fix.
 */
public final class CreateUserUseCase {

    public static final String ACTION = "identity.user.create";

    private final UserStore users;
    private final PasswordHasher hasher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateUserUseCase(UserStore users, PasswordHasher hasher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.users = Objects.requireNonNull(users, "users");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    /**
     * @param caller has to be an OWNER of the tenant the person is being created in
     * @param password the initial secret; hashed here and nowhere written to the chain or the returned record
     * @return the created account, whose {@code passwordHash} is the stored form — callers get the identity
     *         fields, never the hash
     */
    public UserAccount create(
            Principal caller, String loginName, String displayName, char[] password, Set<Role> roles, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PROVISION_USER, caller.tenant());

        if (!AccountPolicy.validLoginName(loginName)) {
            throw new IllegalArgumentException("a new account needs a valid login name: "
                    + AccountPolicy.loginNameRules() + "; got: " + shorten(loginName));
        }
        if (AccountPolicy.weakPassword(password)) {
            throw new IllegalArgumentException(
                    "an initial password has to be at least " + AccountPolicy.MIN_PASSWORD_LENGTH + " characters");
        }
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("an account with no role in this tenant could not sign in; "
                    + "a membership has to be part of creating it");
        }

        String shown = displayName == null || displayName.isBlank() ? loginName : displayName.trim();
        if (shown.length() > AccountPolicy.MAX_DISPLAY_NAME_CHARS) {
            // The column is 128. Without this the whole creation is refused by the engine on the cluster
            // delivery — the account row and its chain event both roll back, and the operator gets a 500 for a
            // name that was merely long — while the standalone delivery stores it whole, so the same request
            // succeeds on one box and fails on the other. Measured both ways 2026-11-05.
            throw new IllegalArgumentException("a display name is at most " + AccountPolicy.MAX_DISPLAY_NAME_CHARS
                    + " characters, got " + shown.length());
        }
        // Not local(...): this secret was chosen by the caller for somebody else, and the flag is what stops
        // that from becoming permanent. The bootstrap door is the opposite case — there, the person typing the
        // password and the person it belongs to are the same.
        UUID id = UUID.randomUUID();
        RoleBasedAuthorizer.requireRow(
                caller, Action.PROVISION_USER, ResourceType.MEMBERSHIP, caller.tenant(), id, id.toString());
        RolePolicy.requireLegacyRolesSubset(caller, roles);
        UserAccount account = UserAccount.localAwaitingRotation(id, loginName, shown, hasher.hash(password), now);

        // The secret has done its work; keep no copy in a variable that outlives this call.
        Arrays.fill(password, (char) 0);

        String rolesNamed = roles.stream()
                .map(Enum::name)
                .sorted()
                .reduce((a, b) -> a + "," + b)
                .orElse("");
        unitOfWork.run(() -> {
            users.save(account, caller.tenant(), roles, now);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + loginName,
                    AuditDetails.of("role", rolesNamed),
                    now));
        });
        return account;
    }

    /**
     * Refusals quote what they were given, because "your login name is invalid" without the rejected value
     * sends the operator to look at the wrong string. It is bounded so a paste of a kilobyte cannot become a
     * kilobyte of response body.
     */
    private static String shorten(String value) {
        if (value == null) {
            return "nothing";
        }
        return value.length() <= 80 ? value : value.substring(0, 80) + "…";
    }
}
