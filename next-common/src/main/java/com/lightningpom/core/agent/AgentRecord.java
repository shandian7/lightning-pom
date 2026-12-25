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
package com.lightningpom.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;

/**
 * An enrolled machine. {@code publicKey} is the hex-encoded Ed25519 subject key that must sign every
 * challenge on this agent's sessions; changing it requires a new enrollment.
 */
public record AgentRecord(
        AgentId id,
        TenantId tenant,
        String name,
        String publicKey,
        String agentVersion,
        Instant enrolledAt,
        Instant lastSeenAt,
        Instant revokedAt,
        SubjectKind kind) {

    /**
     * Both are {@code VARCHAR(64)} for the name ({@code agent.name} in V2 and {@code enrollment_code.agent_name}
     * in V1) and {@code VARCHAR(32)} for the version. Measured 2026-11-04 on MySQL 26.10, which runs
     * {@code STRICT_TRANS_TABLES}: a 100-character machine name was refused at the code row
     * ({@code Data too long for column 'agent_name'}) and again at the roster row ({@code 'name'}), and a
     * 40-character {@code agentVersion} at the roster row ({@code 'agent_version'}); SQLite stored all three
     * whole. The bounds live here because the platform takes both strings from callers - the machine name is
     * typed by an operator when a code is minted, and the version arrives in the joining machine's own body.
     */
    public static final int MAX_NAME_CHARS = 64;

    public static final int MAX_VERSION_CHARS = 32;

    public AgentRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(publicKey, "publicKey");
        Objects.requireNonNull(agentVersion, "agentVersion");
        Objects.requireNonNull(enrolledAt, "enrolledAt");
        Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        Objects.requireNonNull(kind, "kind");
    }

    /** The fleet's shape: every row written before V48, and every machine that is dispatchable. */
    public AgentRecord(
            AgentId id,
            TenantId tenant,
            String name,
            String publicKey,
            String agentVersion,
            Instant enrolledAt,
            Instant lastSeenAt,
            Instant revokedAt) {
        this(id, tenant, name, publicKey, agentVersion, enrolledAt, lastSeenAt, revokedAt, SubjectKind.AGENT);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public AgentRecord seenAt(Instant seen) {
        return new AgentRecord(id, tenant, name, publicKey, agentVersion, enrolledAt, seen, revokedAt, kind);
    }

    public AgentRecord revokedAt(Instant revoked) {
        return new AgentRecord(id, tenant, name, publicKey, agentVersion, enrolledAt, lastSeenAt, revoked, kind);
    }
}
