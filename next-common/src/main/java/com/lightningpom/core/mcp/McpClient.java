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
package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.UUID;

/**
 * One registered MCP client. The plaintext token leaves the process exactly once, at registration; the row keeps
 * a hash for constant-time comparison and a sealed copy for the management page's connectivity check.
 */
public record McpClient(
        TenantId tenant,
        UUID id,
        String clientId,
        String name,
        Role role,
        String tokenPrefix,
        String tokenSha256,
        SealedSecret tokenSecret,
        String createdBy,
        Instant createdAt,
        Instant revokedAt,
        Instant lastUsedAt) {

    public boolean active() {
        return revokedAt == null;
    }
}
