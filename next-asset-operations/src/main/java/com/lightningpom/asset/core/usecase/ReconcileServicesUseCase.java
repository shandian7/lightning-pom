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
import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Re-delivers an agent's definitions when its session authenticates. The control plane is the truth and
 * the agent caches the last frame it accepted, so a connect is the moment edits made while the agent was offline
 * catch up. Re-delivery is idempotent on the agent: an identical version is acknowledged without disturbing the
 * running process. A delete made while the agent was offline is not tombstoned here — full snapshot reconciliation
 * (the agent naming what it still holds) is the snapshot-reconciliation closeout.
 */
public final class ReconcileServicesUseCase {

    private final ServiceDefinitionStore definitions;
    private final ServiceEnvironmentCipher cipher;
    private final AgentStore agents;
    private final ServiceGateway gateway;

    public ReconcileServicesUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway) {
        this.definitions = definitions;
        this.cipher = cipher;
        this.agents = agents;
        this.gateway = gateway;
    }

    public void reconcile(TenantId tenant, AgentId agentId) {
        AgentRecord agent = agents.findById(tenant, agentId).orElse(null);
        if (agent == null || agent.revokedAt() != null) {
            return;
        }
        List<ServiceDefinition> owned = definitions.listByAgent(tenant, agentId.value());
        List<String> snapshot = new ArrayList<>(owned.size());
        for (ServiceDefinition definition : owned) {
            snapshot.add(definition.id().toString());
            Map<String, String> environment =
                    definition.environment() == null ? Map.of() : cipher.open(definition.environment());
            ServiceDefinitionPayload payload = new ServiceDefinitionPayload(
                    definition.id().toString(),
                    definition.agentId().toString(),
                    definition.name(),
                    definition.runMode(),
                    definition.mainClass(),
                    definition.jvmArgs(),
                    definition.args(),
                    definition.command(),
                    definition.scriptId() == null ? null : definition.scriptId().toString(),
                    definition.workingDirectory(),
                    environment,
                    definition.restartPolicy(),
                    definition.autoStart(),
                    definition.logMaxBytes(),
                    definition.logKeepFiles(),
                    definition.version(),
                    definition.probe());
            try {
                gateway.deliverDefinition(agent, payload);
            } catch (AgentUnreachableException gone) {
                return;
            } catch (ServiceRejectedException bestEffortFailure) {
                // One stale row must not stop the rest of the snapshot reaching the agent.

                System.getLogger(ReconcileServicesUseCase.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }
        gateway.deliverSnapshot(agent, snapshot);
    }
}
