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

import java.util.Objects;

/**
 * The verified claims an OIDC login is resolved from.
 *
 * <p>Only the claims this delivery binds on are carried: the stable pair {@code (issuer, subject)}, and the one
 * spelling a first sign-in may match an existing local account by. Nothing here is trusted until the transport has
 * verified the ID token's signature, issuer, audience, nonce and lifetime; this record is the boundary where the
 * protocol adapter stops and the identity rules begin.
 *
 * <p>{@code emailVerified} is the issuer's assertion about {@code email}. It is read only when the email is what
 * matched an account, because an unverified address is not evidence that the mailbox belongs to the person.
 *
 * <p>{@code preferredUsername} is carried for the server log only. It is <em>never</em> a matching input: the
 * specification calls it mutable and non-unique, and matching it would let whoever renames themselves to
 * {@code admin} at the issuer claim a local account that never completed an external sign-in.
 */
public record OidcIdentity(
        String issuer, String subject, String preferredUsername, String email, boolean emailVerified) {

    /** The widest issuer and subject the binding table declares. */
    public static final int MAX_IDENTIFIER_CHARS = 255;

    /** The widest email the binding table declares (RFC 5321's forward-path ceiling). */
    public static final int MAX_EMAIL_CHARS = 320;

    public OidcIdentity {
        issuer = requireIdentifier(issuer, "issuer");
        subject = requireIdentifier(subject, "subject");
        if (email != null && email.length() > MAX_EMAIL_CHARS) {
            throw new IllegalArgumentException("email is longer than " + MAX_EMAIL_CHARS + " characters");
        }
        if (preferredUsername != null && preferredUsername.isBlank()) {
            preferredUsername = null;
        }
    }

    private static String requireIdentifier(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > MAX_IDENTIFIER_CHARS) {
            throw new IllegalArgumentException(name + " must be 1-" + MAX_IDENTIFIER_CHARS + " characters");
        }
        return value;
    }
}
