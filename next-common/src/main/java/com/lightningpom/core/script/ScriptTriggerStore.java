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
package com.lightningpom.core.script;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The tenant-scoped store for script triggers.
 *
 * <p>Every method that lists or mutates takes the tenant; the one exception is {@link #findByTokenHash} and
 * {@link #claim}, which are how the public door proves itself. A caller on that door has no session and
 * therefore no tenant to pass: the token <em>is</em> the address, and the tenant is a fact read back from the
 * row it resolves to. The column is globally unique for exactly that reason.
 *
 * <p>{@link #claim} is the rate limit and the liveness check in one conditional update. Reading the row,
 * deciding in Java and then writing would let two control-plane instances spend the same window twice; the
 * WHERE clause is the only place the decision is safe.
 */
public interface ScriptTriggerStore {

    /** @throws ScriptTriggerNameTakenException when this script already has a trigger with that name */
    void create(ScriptTrigger trigger);

    Optional<ScriptTrigger> findByTokenHash(String tokenHash);

    Optional<ScriptTrigger> find(TenantId tenant, UUID scriptId, UUID triggerId);

    PageResult<ScriptTrigger> page(TenantId tenant, UUID scriptId, PageRequest request);

    /** @return false when the row is already revoked, so the answer can say "already" rather than lie */
    boolean revoke(TenantId tenant, UUID scriptId, UUID triggerId, Instant at);

    /**
     * Closes every still-open door of one script in a single conditional update, and reports how many rows it
     * closed.
     *
     * <p>Deletion is the case this exists for: a script's triggers are its public doors, and a door left open
     * after the script goes would still spend the rate-limit window on a run that cannot start. Revoking rather
     * than deleting keeps the row as evidence that the door existed - the same choice {@link #revoke} makes -
     * while making the public route answer the clean "not accepted" refusal instead of failing deep inside the
     * run. The statement carries the tenant and the script id, so it cannot reach another tenant's triggers.
     *
     * @return how many triggers were still open and are now revoked
     */
    int revokeAllForScript(TenantId tenant, UUID scriptId, Instant at);

    /**
     * Spends one use of this trigger if, and only if, it is not revoked, not expired, and its own minimum
     * interval has elapsed since the last use.
     *
     * @return true when this call moved {@code last_used_at}; false when the row refused it for any of the
     *     three reasons above
     */
    boolean claim(String tokenHash, Instant now);
}
