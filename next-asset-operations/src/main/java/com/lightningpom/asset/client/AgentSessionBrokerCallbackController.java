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
package com.lightningpom.asset.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The door the agent session broker knocks on.
 *
 * <p>The broker cannot hold a listener, so it holds an address instead; this controller is that address.
 * Each callback is recorded in the smallest shape that carries the event and handed straight to the listener
 * the platform wired, so the service domain sees exactly what it would have seen in one process.
 */
@RestController
@RequestMapping(RemoteAgentSessionBroker.CALLBACK_PATH)
public class AgentSessionBrokerCallbackController {

    private final RemoteAgentSessionBroker broker;

    public AgentSessionBrokerCallbackController(RemoteAgentSessionBroker broker) {
        this.broker = broker;
    }

    /** An agent proved who it is: the service definitions have to be caught up with it. */
    @PostMapping("/authenticated")
    public void authenticated(@RequestBody AgentSessionAuthenticated event) {
        broker.authenticated(TenantId.parse(event.tenant()), AgentId.parse(event.agentId()));
    }

    /** An agent reported a runtime on its own: the read face has to be mirrored. */
    @PostMapping("/runtime-report")
    public void runtimeReport(@RequestBody AgentSessionRuntimeReport event) {
        broker.runtimeReport(TenantId.parse(event.tenant()), event.report());
    }
}
