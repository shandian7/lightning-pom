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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import java.time.Clock;

/** Sends a stop frame for one stage a runner reported as still running. */
final class CancellationStopSender {

    private final PipelineCancellationDispatcher host;
    private final BuildGateway builds;
    private final CommandGateway commands;
    private final CommandRunStore commandRuns;
    private final AgentStore agents;
    private final Clock clock;

    CancellationStopSender(
            PipelineCancellationDispatcher host,
            BuildGateway builds,
            CommandGateway commands,
            CommandRunStore commandRuns,
            AgentStore agents,
            Clock clock) {
        this.host = host;
        this.builds = builds;
        this.commands = commands;
        this.commandRuns = commandRuns;
        this.agents = agents;
        this.clock = clock;
    }

    String stopReported(PipelineRun run, PipelineStageRun stage) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        String token = stage.cancelAckToken() != null ? stage.cancelAckToken() : "late-" + stage.id();
        try {
            switch (host.kind(run, stage)) {
                case BUILD -> {
                    if (stage.runnerId() == null || stage.buildRunId() == null) {
                        return null;
                    }
                    builds.cancel(
                            AgentId.parse(stage.runnerId().toString()),
                            stage.buildRunId().toString(),
                            run.id().toString(),
                            stage.id().toString(),
                            stage.attempt(),
                            token,
                            true);
                }
                case SCRIPT -> {
                    if (stage.targetId() == null || stage.commandRunId() == null) {
                        return null;
                    }
                    commands.abort(
                            agents.findById(tenant, new AgentId(stage.targetId()))
                                    .orElseThrow(),
                            commandRuns
                                    .find(tenant, stage.commandRunId())
                                    .orElseThrow()
                                    .commandId(),
                            "pipeline recovery reconciliation",
                            clock.instant(),
                            run.id().toString(),
                            stage.id().toString(),
                            stage.attempt(),
                            token,
                            true);
                }
                default -> {
                    return null;
                }
            }
            return token;
        } catch (CommandAbortRefusedException | AgentUnreachableException _) {
            // The command is not running on that machine any more (or the machine is already gone): the report
            // was stale, and a stop that was already carried out needs no second frame.
            return null;
        }
    }
}
