package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import java.util.ArrayList;
import java.util.List;

/** The audit trail a test watches, and the store the service writes through. */
public final class RecordingAuditRecorder implements AuditRecorder {

    private final List<AuditEvent> events = new ArrayList<>();
    public final InMemoryMcpServerStore store = new InMemoryMcpServerStore();

    @Override
    public void append(AuditEvent event) {
        events.add(event);
    }

    @Override
    public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
        return List.of();
    }

    @Override
    public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
        return List.of();
    }
}
