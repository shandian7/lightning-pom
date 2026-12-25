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

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service definitions and actions, as the asset-operations service reaches the machine through the
 * gateway that holds its live session.
 */
@RestController
@RequestMapping("/internal/service-gateway")
public class ServiceGatewayInternalController {

    private final ServiceGateway services;
    private final AgentStore agents;

    public ServiceGatewayInternalController(ServiceGateway services, AgentStore agents) {
        this.services = services;
        this.agents = agents;
    }

    /** Upserts one definition and waits for the agent's ack. */
    @PostMapping("/deliver-definition")
    public void deliverDefinition(@RequestBody DeliverDefinitionRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        services.deliverDefinition(agent, request.payload());
    }

    /** Deletes one definition and waits for the agent's ack. */
    @PostMapping("/delete-definition")
    public void deleteDefinition(@RequestBody DeleteDefinitionRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        services.deleteDefinition(agent, request.serviceId(), request.version());
    }

    /** Names the complete set of definitions this agent still owns. */
    @PostMapping("/deliver-snapshot")
    public void deliverSnapshot(@RequestBody DeliverSnapshotRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        services.deliverSnapshot(agent, request.serviceIds());
    }

    /** Asks for start/stop/restart and waits for the action result. */
    @PostMapping("/control")
    public void control(@RequestBody ControlRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        services.control(agent, request.serviceId(), request.action());
    }

    /** The newest lines of one service's output. */
    @PostMapping("/tail-logs")
    public ServiceLogTail tailLogs(@RequestBody TailLogsRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return services.tailLogs(agent, request.serviceId(), request.tailLines());
    }

    /** Clears one service's log files; answers how many files the agent removed. */
    @PostMapping("/clear-logs")
    public Cleared clearLogs(@RequestBody ClearLogsRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        int files = services.clearLogs(agent, request.serviceId());
        return new Cleared(files);
    }

    /** One definition to deliver. */
    public record DeliverDefinitionRequest(InternalAgentRef agent, ServiceDefinitionPayload payload) {}

    /** One definition to delete at the version the caller last read. */
    public record DeleteDefinitionRequest(InternalAgentRef agent, String serviceId, long version) {}

    /** The ids of every definition the agent still owns. */
    public record DeliverSnapshotRequest(InternalAgentRef agent, List<String> serviceIds) {}

    /** One service action. */
    public record ControlRequest(InternalAgentRef agent, String serviceId, ServiceAction action) {}

    /** One service's tail request. */
    public record TailLogsRequest(InternalAgentRef agent, String serviceId, int tailLines) {}

    /** One service's log-clear request. */
    public record ClearLogsRequest(InternalAgentRef agent, String serviceId) {}

    /** How many log files the agent removed. */
    public record Cleared(int files) {}
}
