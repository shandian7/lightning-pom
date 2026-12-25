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
package com.lightningpom.asset.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;

/** One upgrade attempt. The package bytes and signature are never stored here. */
public record AgentUpgradeRecord(
        TenantId tenant,
        String id,
        AgentId agentId,
        String packageName,
        String fromVersion,
        String toVersion,
        String packageSha256,
        AgentUpgradeStatus status,
        String detail,
        String leaseOwner,
        Instant leaseExpiresAt,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {

    public static final int MAX_DETAIL_CHARS = 512;

    public AgentUpgradeRecord {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new IllegalArgumentException("upgrade id is required and bounded");
        }
        if (detail != null && detail.length() > MAX_DETAIL_CHARS) {
            throw new IllegalArgumentException("detail is too long");
        }
        detail = detail == null ? "" : detail;
    }

    public AgentUpgradeRecord withStatus(AgentUpgradeStatus next, String reason, Instant now) {
        return new AgentUpgradeRecord(
                tenant,
                id,
                agentId,
                packageName,
                fromVersion,
                toVersion,
                packageSha256,
                next,
                reason,
                leaseOwner,
                leaseExpiresAt,
                createdBy,
                createdAt,
                now);
    }
}
