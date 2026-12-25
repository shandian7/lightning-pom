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
package com.lightningpom.core.identity;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One read's answer about the session making a request: the registry row is live, and what the two
 * request-level account gates need to know about its owner.
 *
 * <p>It exists because those questions used to cost three statements per request — the session filter's
 * liveness read, the rotation guard's account read and the MFA guard's registration read — on the standalone
 * delivery, whose SQLite pool is deliberately one connection. One statement joining {@code operator_session}
 * to {@code app_user} and {@code app_user_mfa} answers all three, and the request reads it once.
 *
 * <p>The answer is request-scoped, never cached anywhere that outlives the request. That is the whole reason it
 * can be trusted: an evicted session, a password somebody just reset back onto the account, or an authenticator
 * confirmed a second ago is visible at the next request, not after a cache entry expires.
 *
 * <p>{@code accountPresent} is false when the session row outlived its account row. That state should not
 * happen, and it is carried rather than folded into "no session": the filter treats the session as revoked while
 * {@link com.lightningpom.identity.core.usecase.AwaitingPasswordChangeUseCase} answers it the way it answers a missing
 * account — as still owing the change — because those are the two readings the pre-snapshot code had.
 */
public record SessionAccountState(
        UUID userId,
        boolean accountPresent,
        boolean passwordChangeRequired,
        boolean mfaEnrolled,
        boolean mfaPending,
        Instant lastSeenAt) {

    public SessionAccountState {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        if (!accountPresent && (passwordChangeRequired || mfaEnrolled || mfaPending)) {
            throw new IllegalArgumentException("an absent account carries no account state");
        }
        if (mfaEnrolled && mfaPending) {
            throw new IllegalArgumentException("a registration is either confirmed or pending, never both");
        }
    }
}
