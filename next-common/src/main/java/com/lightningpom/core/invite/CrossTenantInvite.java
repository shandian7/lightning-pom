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
package com.lightningpom.core.invite;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One cross-tenant invite code: the issuer's offer of a resource they own, redeemed once (or a bounded
 * number of times) by an administrator of another tenant. Only the SHA-256 hex of the plaintext code is
 * persisted; the plaintext exists solely in the creation response.
 *
 * <p>A grant invite names the issuer's own definition plus the side of the grant they offer
 * ({@code UPSTREAM} or {@code DOWNSTREAM}); a template-share invite names one of the issuer's templates
 * and carries no side. Redemption reuses the grant/share domain rules, so the side is what tells the
 * receiving tenant which end of the pair its own definition is.
 */
public record CrossTenantInvite(
        UUID id,
        String tokenHash,
        InviteType inviteType,
        UUID issuerTenantId,
        String issuerUserId,
        UUID resourceId,
        OfferedSide offeredSide,
        int maxUses,
        int usedCount,
        Instant expiresAt,
        Instant revokedAt,
        Instant createdAt) {

    public enum InviteType {
        GRANT,
        TEMPLATE_SHARE
    }

    /** Which end of a pipeline grant the issuing tenant owns; null for a template share. */
    public enum OfferedSide {
        UPSTREAM,
        DOWNSTREAM
    }

    public CrossTenantInvite {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(inviteType, "inviteType");
        Objects.requireNonNull(issuerTenantId, "issuerTenantId");
        Objects.requireNonNull(issuerUserId, "issuerUserId");
        Objects.requireNonNull(resourceId, "resourceId");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        if (maxUses < 1) {
            throw new IllegalArgumentException("maxUses must be at least 1");
        }
        if (usedCount < 0 || usedCount > maxUses) {
            throw new IllegalArgumentException("usedCount must stay between 0 and maxUses");
        }
        if (revokedAt != null && revokedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("revokedAt cannot precede createdAt");
        }
    }

    /** The state a redemption's conditional update enforces: unrevoked, unexpired and still unused. */
    public boolean usableAt(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt) && usedCount < maxUses;
    }
}
