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
package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One bearer-token door into a build configuration (P2#17). The existing {@code build_hook} is an HMAC secret
 * for a service that can sign a request; a CI job that only knows how to send an Authorization header needs a
 * token instead, and putting both credentials on one row would make "who signed this" a guess.
 *
 * <p>The row holds the digest and a short prefix, never the plaintext - the same boundary the script trigger
 * and the enrollment code use. The target is fixed at creation: a caller cannot name a runner or a branch per
 * request, so one narrow automation door never becomes a general dispatch channel. {@code minIntervalSeconds}
 * is the row's own rate limit, claimed by one conditional update in the store rather than read-then-write, so
 * two control-plane instances cannot spend the same window twice.
 */
public record BuildTrigger(
        UUID id,
        TenantId tenant,
        UUID configId,
        String name,
        String tokenHash,
        String tokenPrefix,
        int minIntervalSeconds,
        Instant expiresAt,
        Instant revokedAt,
        Instant lastUsedAt,
        Instant createdAt,
        String createdBy) {

    public static final int MAX_NAME_CHARS = 64;
    /** 32 random bytes in unpadded Base64Url plus a two-character family prefix. */
    public static final int TOKEN_CHARS = 46;

    public static final int MAX_PREFIX_CHARS = 16;
    /** A day is the ceiling: a door nobody can close for longer than that is a deployment mistake. */
    public static final int MAX_MIN_INTERVAL_SECONDS = 86_400;

    public BuildTrigger {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        if (name == null || name.isBlank() || name.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("a trigger name is 1 to " + MAX_NAME_CHARS + " characters");
        }
        if (!name.equals(name.strip())) {
            throw new IllegalArgumentException("a trigger name cannot start or end with whitespace");
        }
        if (minIntervalSeconds < 0 || minIntervalSeconds > MAX_MIN_INTERVAL_SECONDS) {
            throw new IllegalArgumentException("minIntervalSeconds must be 0 to " + MAX_MIN_INTERVAL_SECONDS);
        }
        if (expiresAt == null || !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("an expiry must be in the future");
        }
    }

    /** REVOKED beats EXPIRED: a door somebody closed on purpose should read that way. */
    public TriggerState stateAt(Instant now) {
        if (revokedAt != null) {
            return TriggerState.REVOKED;
        }
        return expiresAt.isAfter(now) ? TriggerState.ACTIVE : TriggerState.EXPIRED;
    }

    public enum TriggerState {
        ACTIVE,
        EXPIRED,
        REVOKED
    }
}
