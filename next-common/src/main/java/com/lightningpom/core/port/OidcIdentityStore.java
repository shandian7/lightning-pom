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
package com.lightningpom.core.port;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Which local account an external identity has been bound to.
 *
 * <p>The stable key is {@code (issuer, subject)}: neither is chosen by this platform, and the pair is what the
 * issuer promises not to reassign. Email is a matching hint used only on a first sign-in, and only for accounts
 * that hold no privileged role; once a binding exists it is what resolves the person, so an address that changes
 * hands does not change who signs in.
 *
 * <p>Two uniqueness rules live in the schema rather than here: one subject belongs to one account, and one
 * account has at most one subject per issuer. {@link #bindIfAbsent} reports a collision instead of silently
 * rebinding, because a rebind is an account takeover dressed as a retry.
 *
 * <p>Rows are global like {@code app_user}: authentication resolves a person before a tenant is chosen.
 */
public interface OidcIdentityStore {

    Optional<UUID> findUserId(String issuer, String subject);

    /**
     * Writes the first binding for this subject, or reports that a uniqueness rule refused it.
     *
     * <p>{@code false} means the caller has to read the rows and decide: either the subject already belongs to
     * this same account (a concurrent first login, which is success), or it belongs to somebody else / this
     * account is already bound to a different subject under this issuer, which is a refusal.
     */
    boolean bindIfAbsent(UUID userId, String issuer, String subject, String email, Instant at);

    /** Records the latest successful external sign-in; this is evidence, never an authentication input. */
    void recordLogin(UUID userId, String issuer, String subject, String email, Instant at);

    /**
     * Removes the one binding this account holds under {@code issuer}, so a wrong or contested binding can be
     * repaired instead of living forever.
     *
     * <p>The row is global and the account keeps its local credential; unbinding therefore narrows how a person
     * signs in, it never deletes the person. Returns whether a row existed, which is what lets the caller answer
     * one authored refusal rather than inventing a second meaning for "already absent".
     */
    boolean unbind(UUID userId, String issuer);
}
