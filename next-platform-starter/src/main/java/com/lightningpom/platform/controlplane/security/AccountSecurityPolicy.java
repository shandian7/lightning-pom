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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.MfaPolicy;
import com.lightningpom.core.security.Principal;
import java.util.Objects;

/**
 * The two account-state rules the request gates enforce, as one owner rather than three reads.
 *
 * <p>Before the split these answers came from identity's usecases, because only identity served a signed-in
 * request. After it the access gateway is the edge every browser request crosses, so a transparent proxy would
 * otherwise let a session that still owes a password change - or whose roles demand a second factor it has not
 * confirmed - reach a domain service that knows nothing about either gate. The rules are functions of facts the
 * shared kernel already carries ({@link SessionAccountState}, the caller's {@link Principal}), which is what lets
 * them live here instead of being copied into the gateway.
 *
 * <p>Both shapes are answered: the per-request {@link SessionAccountState} the filter attached, and a live read
 * when it did not attach one (the shape the guards took before the snapshot existed). A deployment that cannot
 * do the live read passes no stores; that branch is unreachable on the edge, where an authenticated principal
 * means the filter attached a state, and it answers conservatively rather than waving the request through.
 */
public final class AccountSecurityPolicy {

    /** Whether this deployment requires OWNER/OPERATOR enrollment; blank defaults to user-controlled. */
    private final boolean mfaEnforceRequiredRoles;

    /** Reads the account's rotation flag live; optional. */
    private final UserStore users;

    /** Reads the second-factor registration live; optional. */
    private final MfaStore mfa;

    public AccountSecurityPolicy(boolean mfaEnforceRequiredRoles, UserStore users, MfaStore mfa) {
        this.mfaEnforceRequiredRoles = mfaEnforceRequiredRoles;
        this.users = users;
        this.mfa = mfa;
    }

    /**
     * Whether the account still owes itself a password change. Asked about the caller, never about an account
     * the caller names. An account row that no longer exists reads as owing the change, because refusing is the
     * state a person can walk back by signing in again.
     */
    public boolean passwordChangeStillRequired(Principal caller, SessionAccountState state) {
        Objects.requireNonNull(caller, "caller");
        if (state != null) {
            return !state.accountPresent() || state.passwordChangeRequired();
        }
        return users == null
                || users.findById(caller.userId())
                        .map(account -> account.passwordChangeRequired())
                        .orElse(true);
    }

    /**
     * Whether this caller's roles demand a second factor that is not yet confirmed. A pending registration is
     * not enrolled: a secret generated but no code proved must not satisfy the requirement.
     */
    public boolean mfaEnrollmentStillRequired(Principal caller, SessionAccountState state) {
        Objects.requireNonNull(caller, "caller");
        boolean required = mfaEnforceRequiredRoles && MfaPolicy.requiredFor(caller.roles());
        if (!required) {
            return false;
        }
        if (state != null) {
            return !state.mfaEnrolled();
        }
        if (mfa == null) {
            return false;
        }
        return mfa.find(caller.userId()).map(record -> !record.confirmed()).orElse(false);
    }
}
