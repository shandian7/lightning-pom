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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The bearer-token doors into build configurations (P2#17). The public entry point has no tenant in hand, so
 * {@link #findByTokenHash} is deliberately cross-tenant: the digest is the address, and the row it resolves to
 * carries the tenant. {@link #claim} is one conditional update - the rate limit is spent in the database, not in
 * a read followed by a write.
 */
public interface BuildTriggerStore {

    void create(BuildTrigger trigger);

    List<BuildTrigger> list(TenantId tenant, UUID configId);

    Optional<BuildTrigger> findByTokenHash(String tokenHash);

    /** Revokes one row; false when it was already revoked or not this tenant's. */
    boolean revoke(TenantId tenant, UUID configId, UUID id, Instant revokedAt);

    /**
     * Spends this trigger's rate-limit window and stamps last use, in one statement. False when the row is
     * revoked, expired, or still inside its interval - the caller answers 401/429 without a second query.
     */
    boolean claim(String tokenHash, Instant now);
}
