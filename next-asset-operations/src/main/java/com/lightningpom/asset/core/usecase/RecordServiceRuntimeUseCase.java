package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.UUID;

/**
 * Mirrors one runtime report into the control plane's read face (M14-3). A report is evidence the agent sends
 * unsolicited, so this is a machine entry with no caller and no audit chain. The tenant comes from the authenticated
 * session, and the report is only mirrored when it names a definition this tenant owns on this agent — a report
 * for an unknown or foreign service is dropped rather than polluting another tenant's mirror.
 */
public final class RecordServiceRuntimeUseCase {

    private final ServiceDefinitionStore definitions;
    private final ServiceRuntimeStore runtimes;

    public RecordServiceRuntimeUseCase(ServiceDefinitionStore definitions, ServiceRuntimeStore runtimes) {
        this.definitions = definitions;
        this.runtimes = runtimes;
    }

    public void record(TenantId tenant, ServiceRuntimeReport report) {
        UUID serviceId = UUID.fromString(report.serviceId());
        ServiceDefinition definition = definitions.find(tenant, serviceId).orElse(null);
        if (definition == null || !definition.agentId().toString().equals(report.agentId())) {
            return;
        }
        runtimes.upsert(new ServiceRuntime(
                tenant,
                serviceId,
                definition.agentId(),
                report.desiredState(),
                report.actualState(),
                report.pid(),
                report.exitCode(),
                report.restartCount(),
                report.crashTimestamps(),
                report.lastError(),
                Instant.ofEpochMilli(report.reportedAtEpochMillis()),
                report.version(),
                report.health(),
                report.probeError()));
    }
}
