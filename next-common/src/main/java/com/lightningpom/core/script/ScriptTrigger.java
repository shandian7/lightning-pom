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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One public door into a stored script.
 *
 * <p>The row holds the <em>digest</em> of the token and a short prefix for display. The plaintext is returned
 * once, when the trigger is created, and is never stored: a reader of this table - including whoever can read
 * the database - learns that a door exists without learning the key to it. That is the same boundary the
 * enrollment code uses, and it is why {@link #tokenPrefix} is a separate column rather than a slice computed
 * from the hash at render time.
 *
 * <p>The target and the variables are fixed when the trigger is created. A caller that could name an agent or
 * declare variables per request would have turned one narrow automation door into a general command channel,
 * which is the thing this slice exists to avoid. Secrets are not accepted at all: a fixed parameter set is
 * plaintext by definition, and anything that must not be read back has to stay on the interactive route.
 *
 * <p>{@code minIntervalSeconds} is the row's own rate limit. It travels with the row rather than with a
 * configuration so two triggers for the same script can have different budgets, and the claim is a
 * conditional update in the store - not a read followed by a write, which would let two instances of the
 * control plane spend the same window twice.
 */
public record ScriptTrigger(
        UUID id,
        TenantId tenant,
        UUID scriptId,
        String name,
        String tokenHash,
        String tokenPrefix,
        AgentId agentId,
        Map<String, String> variables,
        int minIntervalSeconds,
        Instant expiresAt,
        Instant revokedAt,
        Instant lastUsedAt,
        Instant createdAt,
        String createdBy) {

    /** The script's own name ceiling; a trigger is found by the script it belongs to, not by a global name. */
    public static final int MAX_NAME_CHARS = 64;

    /** The token is 32 random bytes in unpadded Base64Url plus a two-character family prefix. */
    public static final int TOKEN_CHARS = 45;

    /** Enough of the token to tell two rows apart in a console, far too little to guess the rest. */
    public static final int MAX_PREFIX_CHARS = 16;

    /** A day is the ceiling: a door nobody can close for longer than that is a deployment mistake. */
    public static final int MAX_MIN_INTERVAL_SECONDS = 86_400;

    public ScriptTrigger {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(scriptId, "scriptId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        if (name == null || name.isBlank() || name.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("a trigger name is 1 to " + MAX_NAME_CHARS + " characters");
        }
        if (!name.equals(name.strip())) {
            throw new IllegalArgumentException("a trigger name cannot start or end with whitespace");
        }
        if (tokenHash == null || tokenHash.length() != 64) {
            throw new IllegalArgumentException("a trigger stores the 64-character SHA-256 of its token");
        }
        if (tokenPrefix == null || tokenPrefix.isBlank() || tokenPrefix.length() > MAX_PREFIX_CHARS) {
            throw new IllegalArgumentException("a trigger prefix is 1 to " + MAX_PREFIX_CHARS + " characters");
        }
        if (minIntervalSeconds < 0 || minIntervalSeconds > MAX_MIN_INTERVAL_SECONDS) {
            throw new IllegalArgumentException("minIntervalSeconds must be between 0 and " + MAX_MIN_INTERVAL_SECONDS);
        }
        variables = variables == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(variables));
    }

    public boolean revoked() {
        return revokedAt != null;
    }

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    /** The state a console shows: revoked wins over expired, because revocation is the deliberate act. */
    public String stateAt(Instant now) {
        if (revoked()) {
            return "REVOKED";
        }
        if (expiredAt(now)) {
            return "EXPIRED";
        }
        return "ACTIVE";
    }
}
