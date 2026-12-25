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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The request-scoped account state and the two use-case answers read from it.
 *
 * <p>These are the rules the guards apply on every request now, so they are asserted here rather than only through
 * a filter test: the state's own invariant (a row that cannot exist is refused), and the equality between the
 * answer from a state and the answer the live read gives for the same account — the whole design rests on those
 * two shapes being one rule.
 */
class SessionAccountStateTest {

    private static final Instant AT = Instant.parse("2026-11-13T09:00:00Z");
    private static final UUID PERSON = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final Principal OPERATOR =
            new Principal(PERSON.toString(), TenantId.STANDALONE, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER =
            new Principal(PERSON.toString(), TenantId.STANDALONE, Set.of(Role.OBSERVER));

    @Test
    void anAccountThatStillOwesARotationReadsAsAwaiting() {
        AwaitingPasswordChangeUseCase awaiting = new AwaitingPasswordChangeUseCase(unused(UserStore.class));

        assertTrue(awaiting.awaiting(OPERATOR, state(true, true, false, false)));
        assertFalse(awaiting.awaiting(OPERATOR, state(true, false, false, false)));
    }

    @Test
    void anAccountMissingBehindALiveSessionReadsAsAwaiting() {
        AwaitingPasswordChangeUseCase awaiting = new AwaitingPasswordChangeUseCase(unused(UserStore.class));

        assertTrue(
                awaiting.awaiting(OPERATOR, state(false, false, false, false)),
                "the live read answered a missing account as awaiting; the request state must not quietly allow it");
    }

    @Test
    void anEnrolledAccountThatItsRolesRequireIsNotConfined() {
        MfaStatusUseCase status = new MfaStatusUseCase(unused(MfaStore.class), true);

        MfaStatus enrolled = status.status(OPERATOR, state(true, false, true, false));

        assertEquals(new MfaStatus(true, false, true), enrolled);
        assertFalse(
                status.status(OBSERVER, state(true, false, true, false)).required(),
                "an OBSERVER may enroll but is not required to");
    }

    @Test
    void aPendingRegistrationDoesNotSatisfyTheRequirement() {
        MfaStatusUseCase status = new MfaStatusUseCase(unused(MfaStore.class), true);

        MfaStatus pending = status.status(OPERATOR, state(true, false, false, true));

        assertFalse(pending.enrolled(), "a half-finished enrollment is not a second factor");
        assertTrue(pending.pending());
        assertTrue(pending.required());
    }

    @Test
    void theEnforcementSwitchStillLosesOnlyTheRequirement() {
        MfaStatusUseCase status = new MfaStatusUseCase(unused(MfaStore.class), false);

        MfaStatus relaxed = status.status(OPERATOR, state(true, false, false, false));

        assertFalse(relaxed.required());
        assertFalse(relaxed.enrolled());
        assertFalse(relaxed.pending());
    }

    @Test
    void theStateRefusesFactsThatCannotAllBeTrue() {
        assertThrows(NullPointerException.class, () -> new SessionAccountState(null, true, false, false, false, AT));
        assertThrows(
                NullPointerException.class, () -> new SessionAccountState(PERSON, true, false, false, false, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SessionAccountState(PERSON, false, true, false, false, AT),
                "a missing account cannot also owe a password change");
        assertThrows(
                IllegalArgumentException.class,
                () -> new SessionAccountState(PERSON, true, false, true, true, AT),
                "a registration is confirmed or pending, not both");
    }

    private static SessionAccountState state(
            boolean accountPresent, boolean rotationRequired, boolean enrolled, boolean pending) {
        return new SessionAccountState(PERSON, accountPresent, rotationRequired, enrolled, pending, AT);
    }

    /**
     * A store that must not be called: the overload under test takes its answer from the state, and a fallback to
     * the live read here would be a second source of truth rather than a slower one.
     */
    @SuppressWarnings("unchecked")
    private static <T> T unused(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            throw new UnsupportedOperationException("the state overload must not call " + method.getName());
        });
    }
}
