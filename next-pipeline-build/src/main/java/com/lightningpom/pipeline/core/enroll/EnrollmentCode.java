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
package com.lightningpom.pipeline.core.enroll;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Digests;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/**
 * A short-lived, tenant-bound credential that may be exchanged for one agent enrollment. The server
 * stores only {@link #digest()}: the secret is never persisted and never logged, so reading the
 * database does not hand out live credentials.
 *
 * <p>Single use is a state property. The caller must refuse a second exchange for a digest that was
 * already redeemed; this type proves knowledge and validity only.
 */
public record EnrollmentCode(String secret, TenantId tenant, Instant expiresAt) {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SECRET_BYTES = 16;

    public EnrollmentCode {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public static EnrollmentCode issue(TenantId tenant, Duration ttl, Instant now) {
        byte[] raw = new byte[SECRET_BYTES];
        RANDOM.nextBytes(raw);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        return new EnrollmentCode(secret, tenant, now.plus(ttl));
    }

    /**
     * SHA-256 of the secret, hex encoded. This is what belongs in a database column.
     */
    public String digest() {
        return Digests.sha256Hex(secret);
    }

    /**
     * The digest of a code somebody is presenting, which is the same function as {@link #digest()} and has to
     * stay that way: two spellings of "the key this code is stored under" is how a valid code stops matching
     * its own row. Exposed as a static because the party redeeming a code holds only the secret.
     */
    public static String digestOf(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("an empty string is not an enrollment code");
        }
        return Digests.sha256Hex(secret);
    }

    public boolean redeems(Instant now) {
        return !now.isAfter(expiresAt);
    }

    public boolean matches(String presented, Instant now) {
        if (presented == null || !redeems(now)) {
            return false;
        }
        return MessageDigest.isEqual(Digests.sha256(secret), Digests.sha256(presented));
    }

    @Override
    public String toString() {
        return "EnrollmentCode[tenant=" + tenant + ", expiresAt=" + expiresAt + ", secret=redacted]";
    }
}
