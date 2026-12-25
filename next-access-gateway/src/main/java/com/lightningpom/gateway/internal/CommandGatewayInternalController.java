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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The command channel, as the asset-operations service reaches the machine through the gateway that
 * holds its live session.
 */
@RestController
@RequestMapping("/internal/command-gateway")
public class CommandGatewayInternalController {

    private final CommandGateway commands;
    private final AgentStore agents;

    public CommandGatewayInternalController(CommandGateway commands, AgentStore agents) {
        this.commands = commands;
        this.agents = agents;
    }

    /** Sends one command and waits for its result. */
    @PostMapping("/dispatch")
    public CommandResult dispatch(@RequestBody DispatchRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return commands.dispatch(agent, request.spec());
    }

    /** Files or sends one abort instruction and says which of the two happened. */
    @PostMapping("/abort")
    public AbortResponse abort(@RequestBody AbortRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        CommandGateway.AbortOutcome outcome = commands.abort(
                agent, request.commandId(), request.reason(), Instant.ofEpochMilli(request.nowEpochMillis()));
        return new AbortResponse(outcome.name());
    }

    /** Ends the live session with one machine. */
    @PostMapping("/disconnect")
    public void disconnect(@RequestBody DisconnectRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        commands.disconnect(agent.id(), request.reason());
    }

    /** Ends the live session for an id alone, for callers that hold the port's global id and no tenant. */
    @PostMapping("/disconnect-by-id")
    public void disconnectById(@RequestBody DisconnectByIdRequest request) {
        commands.disconnect(AgentId.parse(request.agentId()), request.reason());
    }

    /** One command to send. */
    public record DispatchRequest(InternalAgentRef agent, CommandExecutionSpec spec) {}

    /** One abort instruction. */
    public record AbortRequest(InternalAgentRef agent, String commandId, String reason, long nowEpochMillis) {}

    /** Which of the two abort outcomes happened. */
    public record AbortResponse(String outcome) {}

    /** One session to end. */
    public record DisconnectRequest(InternalAgentRef agent, String reason) {}

    /** One session to end, named by the globally unique agent id alone. */
    public record DisconnectByIdRequest(String agentId, String reason) {}
}
