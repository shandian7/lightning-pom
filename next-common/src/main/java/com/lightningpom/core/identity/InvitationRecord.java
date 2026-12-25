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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One pending invitation, as the store keeps it.
 *
 * <p>The account is not created until the invitation is accepted, so everything an account would need is
 * fixed here up front: the tenant, the login name, the display name and the roles. A stolen secret can
 * therefore join the tenant as the person the inviter named, not as somebody the thief chose.
 *
 * <p>{@code acceptedAt} and {@code revokedAt} are the two terminal states; both null means the row is still
 * waiting. Expiry is compared rather than stored as a third timestamp: the row's own {@code expiresAt} is the
 * deadline, and turning it into a state would mean a sweeper had to run before "expired" became true.
 */
public record InvitationRecord(
        UUID id,
        String digest,
        TenantId tenant,
        String loginName,
        String displayName,
        Set<Role> roles,
        String createdBy,
        Instant createdAt,
        Instant expiresAt,
        Instant acceptedAt,
        Instant revokedAt) {

    public InvitationRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(loginName, "loginName");
        Objects.requireNonNull(roles, "roles");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        roles = Set.copyOf(roles);
    }

    public boolean expired(Instant now) {
        return now.isAfter(expiresAt);
    }

    /** Whether the row could still be accepted at {@code now}. The store's redeem is the authoritative one. */
    public boolean usable(Instant now) {
        return acceptedAt == null && revokedAt == null && !expired(now);
    }
}
