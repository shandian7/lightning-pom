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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.util.List;

/**
 * How the control plane pushes a service definition to its agent and asks for a state change. Each
 * method is a request/answer pair: it sends one frame and waits for the agent's ack or action result, bounded.
 * The control plane is the truth — a definition row stands even when the agent is offline, and the reconcile on
 * the next connect re-delivers it — so a write may treat an unreachable agent as "recorded, not yet delivered",
 * while start/stop/restart need a live machine and surface the unreachable answer.
 */
public interface ServiceGateway {

    /** Upsert one definition; waits for the ack. A refused version is a {@link com.lightningpom.core.service.ServiceRejectedException}. */
    void deliverDefinition(AgentRecord agent, ServiceDefinitionPayload payload);

    /** Delete one definition by id/version; waits for the ack. */
    void deleteDefinition(AgentRecord agent, String serviceId, long version);

    /**
     * Names the complete set of definitions this agent still owns, after a reconcile. An agent with a
     * durable cache uses it to forget what was deleted while the machine was offline. Best-effort: a gateway
     * without a live session does nothing, and the next connect names the set again.
     *
     * <p>The default is a no-op so a test gateway written before the snapshot keeps compiling; the shipped
     * websocket gateway overrides it.
     */
    default void deliverSnapshot(AgentRecord agent, List<String> serviceIds) {}

    /** Ask for start/stop/restart; waits for the action result. */
    void control(AgentRecord agent, String serviceId, ServiceAction action);

    /** Read the newest lines of one service's output; bounded by the request's own tail. */
    ServiceLogTail tailLogs(AgentRecord agent, String serviceId, int tailLines);

    /** Clear one service's log files; answers how many files the agent removed. */
    int clearLogs(AgentRecord agent, String serviceId);
}
