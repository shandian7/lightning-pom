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
