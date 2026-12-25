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

import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.security.MfaPolicy;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.identity.MfaStatus;
import java.util.Objects;

/**
 * Reads whether the caller has a second factor, and whether their roles demand one.
 *
 * <p>Asked live rather than copied into the session, for the same reason {@code AwaitingPasswordChangeUseCase} is:
 * a role change, an enrollment or an OWNER reset all change the answer while a browser is open, and a cached copy
 * would be a second answer to one question.
 *
 * <p>The overload that takes a {@link SessionAccountState} is not that copy: the state is read by the request's
 * filter and used only for that one request, so a new request still gets a live answer. It exists so the request
 * does not ask the same question twice - see the record for why.
 */
public final class MfaStatusUseCase {

    private final MfaStore store;
    /** Optional deployment policy; production defaults to false so enrollment is user-controlled. */
    private final boolean enforceRequiredRoles;

    public MfaStatusUseCase(MfaStore store, boolean enforceRequiredRoles) {
        this.store = Objects.requireNonNull(store, "store");
        this.enforceRequiredRoles = enforceRequiredRoles;
    }

    public MfaStatus status(Principal caller) {
        MfaStore.MfaRecord record = store.find(caller.userId()).orElse(null);
        boolean enrolled = record != null && record.confirmed();
        boolean pending = record != null && !record.confirmed();
        return new MfaStatus(enrolled, pending, requiredFor(caller));
    }

    /**
     * The same answer from a state the request already read.
     *
     * <p>The registration half comes from the snapshot the filter loaded in the same statement as the session
     * and rotation facts; the role half is still the caller's own roles, because that is a fact about the
     * Principal this request stands with rather than about the account row. The store binds the digest to the
     * caller, so {@code caller} is the entry-point shape rather than a parameter that can name somebody else.
     */
    public MfaStatus status(Principal caller, SessionAccountState state) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(state, "state");
        return new MfaStatus(state.mfaEnrolled(), state.mfaPending(), requiredFor(caller));
    }

    /** Whether this caller's roles demand a second factor, in this deployment's enforcement mode. */
    private boolean requiredFor(Principal caller) {
        return enforceRequiredRoles && MfaPolicy.requiredFor(caller.roles());
    }
}
