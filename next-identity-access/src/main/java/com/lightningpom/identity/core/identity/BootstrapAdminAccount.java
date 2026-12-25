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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Creates the first local account when the deployment has none, so a fresh install is reachable.
 *
 * <p>This sits outside {@code core.usecase} on purpose: every operator use case has to name the
 * {@code Principal} it acts for, and there is no principal yet at this point. The actor is recorded
 * as {@code system} rather than inventing a self-granting caller.
 */
public final class BootstrapAdminAccount {

    public static final String ACTION = "identity.bootstrap";

    public enum Outcome {
        CREATED,
        /**
         * The deployment already had accounts when this ran, so no operator login was added.
         */
        SKIPPED_ACCOUNTS_EXIST,
        /**
         * The check said the fleet was empty and the write disagreed: another instance bootstrapping the same
         * shared database won the race a heartbeat earlier. This is not a failure to start - the invariant the
         * bootstrap wants is that an admin exists, not that this node was the one who made it - but it is not a
         * success either, because the password configured here was never applied.
         */
        SKIPPED_ACCOUNT_NAME_TAKEN,
        REJECTED_PASSWORD_TOO_SHORT,
        REJECTED_INVALID_LOGIN_NAME
    }

    private final UserStore users;
    private final PasswordHasher hasher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public BootstrapAdminAccount(UserStore users, PasswordHasher hasher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.users = Objects.requireNonNull(users, "users");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public Outcome run(String loginName, char[] password, TenantId tenant, Instant at) {
        return run(loginName, password, tenant, at, false);
    }

    /**
     * @param requireRotation whether the first sign-in has to replace this secret. A deployment that ships a
     *     known default (the Docker image does) sets this, so the account is usable exactly once with the
     *     published password and the console sends the operator to the rotate screen before anything else.
     */
    public Outcome run(String loginName, char[] password, TenantId tenant, Instant at, boolean requireRotation) {
        if (users.hasAnyUser()) {
            return Outcome.SKIPPED_ACCOUNTS_EXIST;
        }
        if (AccountPolicy.weakPassword(password)) {
            return Outcome.REJECTED_PASSWORD_TOO_SHORT;
        }
        if (!AccountPolicy.validLoginName(loginName)) {
            return Outcome.REJECTED_INVALID_LOGIN_NAME;
        }

        String hash = hasher.hash(password);
        UserAccount admin = requireRotation
                ? UserAccount.localAwaitingRotation(UUID.randomUUID(), loginName, loginName, hash, at)
                : UserAccount.local(UUID.randomUUID(), loginName, loginName, hash, at);
        try {
            unitOfWork.run(() -> {
                users.save(admin, tenant, Role.ownerOnly(), at);
                audit.append(AuditEvent.of(
                        tenant, "system", ACTION, AuditTargets.USER + loginName, AuditDetails.of("role", "OWNER"), at));
            });
        } catch (LoginNameAlreadyTakenException taken) {
            // The answer comes from the write rather than from a second read before it: one row per login name
            // is what the unique index enforces, so the loser of a simultaneous bootstrap is told by the engine.
            // The event appended in the same transaction rolls back with it, which is why exactly one node ends
            // up on the chain.
            return Outcome.SKIPPED_ACCOUNT_NAME_TAKEN;
        }
        return Outcome.CREATED;
    }
}
