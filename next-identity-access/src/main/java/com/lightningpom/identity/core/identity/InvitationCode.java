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

import com.lightningpom.core.security.Digests;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/**
 * A short-lived secret that may be exchanged for one new account.
 *
 * <p>The server stores only {@link #digest()}. The secret appears in the response that minted it and nowhere
 * else: no list, no audit detail, no log line. A table an operator can read therefore does not hold anything
 * that would let them join a tenant as somebody else.
 *
 * <p>Thirty-two bytes rather than the enrollment code's sixteen: a live invitation writes an account and a
 * membership, so the guessable space is sized for a credential that grants a human identity rather than one
 * that enrolls a machine.
 *
 * <p>Single use is a database state, not a property of this type: {@code AccountInvitationStore.redeem} is the
 * statement that decides which of two simultaneous acceptors wins. This record proves knowledge and the
 * expiry it was issued with.
 */
public record InvitationCode(String secret, Instant expiresAt) {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SECRET_BYTES = 32;

    public InvitationCode {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public static InvitationCode issue(Duration ttl, Instant now) {
        byte[] raw = new byte[SECRET_BYTES];
        RANDOM.nextBytes(raw);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        return new InvitationCode(secret, now.plus(ttl));
    }

    /** What belongs in {@code account_invitation.digest}: SHA-256 of the secret, hex encoded. */
    public String digest() {
        return Digests.sha256Hex(secret);
    }

    /**
     * The digest of a secret somebody is presenting. It has to stay the same function as {@link #digest()}:
     * two spellings of "the key an invitation is stored under" is how a valid invitation stops matching its
     * own row.
     */
    public static String digestOf(String presented) {
        if (presented == null || presented.isBlank()) {
            throw new IllegalArgumentException("an empty string is not an invitation code");
        }
        return Digests.sha256Hex(presented);
    }

    public boolean redeems(Instant now) {
        return !now.isAfter(expiresAt);
    }

    @Override
    public String toString() {
        return "InvitationCode[expiresAt=" + expiresAt + ", secret=redacted]";
    }
}
