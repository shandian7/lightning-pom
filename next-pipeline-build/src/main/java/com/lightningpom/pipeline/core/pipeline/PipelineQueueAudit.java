package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import java.time.Instant;

public final class PipelineQueueAudit {

    private PipelineQueueAudit() {}

    public static void record(
            AuditRecorder audit, TenantId tenant, PipelineQueueItem item, String action, String reason, Instant now) {
        audit.append(AuditEvent.of(
                tenant,
                "system:pipeline",
                action,
                AuditTargets.PIPELINE_QUEUE + item.id(),
                AuditDetails.of(
                        "tenantId", tenant.value().toString(),
                        "runId", item.runId().toString(),
                        "subjectType", item.subjectType().name(),
                        "subjectId", item.subjectId().toString(),
                        "reason", reason),
                now));
    }
}
