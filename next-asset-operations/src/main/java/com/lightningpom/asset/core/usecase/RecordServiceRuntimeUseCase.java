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
 * Mirrors one runtime report into the control plane's read face. A report is evidence the agent sends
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
