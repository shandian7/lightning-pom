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

import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Principal;
import java.util.Objects;

/**
 * Whether an account still owes a password change to itself.
 *
 * <p>Read live, on purpose, rather than copied into the session at login: the answer changes the moment the
 * person rotates the secret, and a session that kept saying "still required" would lock them out of work they
 * have already finished, while a session that kept saying "not required" would let an account created by an
 * administrator use it once before ever choosing its own secret. Either way the copy is a second answer to one
 * question, and second answers are how the old product drifted.
 *
 * <p>An account that cannot be found is answered as awaiting. That state should not happen — it means the
 * session outlived the row — and of the two wrong answers, refusing is the one a person can walk back by
 * signing in again, while allowing would put a secret nobody owns onto the wire.
 */
public final class AwaitingPasswordChangeUseCase {

    private final UserStore users;

    public AwaitingPasswordChangeUseCase(UserStore users) {
        this.users = Objects.requireNonNull(users, "users");
    }

    /**
     * Asked about the caller, never about an account the caller names. Every real question of this shape is
     * "do I still owe a password change"; taking a raw {@code UUID} would let a caller ask it about somebody
     * else and left the "self only" rule to be re-enforced at each of the three call sites.
     */
    public boolean awaiting(Principal caller) {
        return users.findById(caller.userId())
                .map(account -> account.passwordChangeRequired())
                .orElse(true);
    }

    /**
     * The same answer from a state the request already read.
     *
     * <p>The filter loads {@link SessionAccountState} once per request (one statement, session row plus account
     * row plus registration) and the guards ask through this method, so the request does not repeat the read the
     * filter just made. The state names its own account and the store binds the session digest to the caller's
     * id, so {@code caller} is the entry-point shape rather than a parameter this answer can be steered with.
     *
     * <p>The rule is the same as the live read's, including the missing-account half: no account row means the
     * secret is nobody's, which reads as awaiting rather than as answered.
     */
    public boolean awaiting(Principal caller, SessionAccountState state) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(state, "state");
        return !state.accountPresent() || state.passwordChangeRequired();
    }
}
