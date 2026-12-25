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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import java.time.Clock;

/** Audit row writer for confirmed write-tool calls. */
final class McpWriteAudit {

    private McpWriteAudit() {}

    static void record(
            AuditRecorder audit,
            Clock clock,
            String tool,
            TenantId tenant,
            String clientId,
            boolean destructive,
            String status) {
        audit.append(AuditEvent.of(
                tenant,
                "mcp:" + clientId,
                McpToolRegistry.ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("tool", tool, "status", status, "kind", destructive ? "destructive" : "write"),
                clock.instant()));
    }
}
