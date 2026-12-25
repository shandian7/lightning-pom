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
package com.lightningpom.asset.core.terminal;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One issued terminal ticket. Only the digest of the token is stored; the token itself lives in the URL.
 *
 * <p>{@code sessionDigest} is the operator session that asked for the ticket, or null for a row written before
 * that column existed. It is what lets the open PTY notice that the session which owns it was evicted: the socket
 * carries a ticket, not a cookie, so without this the only check left was the ticket's own one-time use.
 */
public record TerminalTicket(
        String tokenDigest,
        TenantId tenant,
        String userId,
        UUID assetId,
        Instant expiresAt,
        Instant createdAt,
        String sessionDigest) {

    public TerminalTicket(
            String tokenDigest, TenantId tenant, String userId, UUID assetId, Instant expiresAt, Instant createdAt) {
        this(tokenDigest, tenant, userId, assetId, expiresAt, createdAt, null);
    }

    public TerminalTicket {
        Objects.requireNonNull(tokenDigest, "tokenDigest");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(assetId, "assetId");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("a terminal ticket must expire after it was created");
        }
    }
}
