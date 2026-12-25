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
package com.lightningpom.pipeline.client;

import com.lightningpom.protocol.StageActivityAck;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The door the agent session broker knocks on.
 *
 * <p>The broker cannot hold a listener, so it holds an address instead; this controller is that address.
 * Each callback is handed straight to the listener the platform wired, so the pipeline service sees exactly
 * what it would have seen in one process.
 */
@RestController
@RequestMapping(UnwiredAgentSessionHandler.CALLBACK_PATH)
public class AgentSessionCallbackController {

    private final UnwiredAgentSessionHandler handler;

    public AgentSessionCallbackController(UnwiredAgentSessionHandler handler) {
        this.handler = handler;
    }

    /** A stage ended: the cancellation that was waiting for it may now be answered. */
    @PostMapping("/stage-exit-acks")
    public void stageExitAcks(@RequestBody UnwiredAgentSessionHandler.StageExitAckEvent event) {
        handler.stageExitAck(event);
    }

    /** An agent came back: whatever it was running has to be reconciled. */
    @PostMapping("/agent-reconnects")
    public void agentReconnects(@RequestBody UnwiredAgentSessionHandler.AgentReconnectEvent event) {
        handler.agentReconnect(event);
    }

    /** A runner says what it is still running; the acknowledgement travels back in the answer. */
    @PostMapping("/stage-activities")
    public StageActivityAck stageActivities(@RequestBody UnwiredAgentSessionHandler.StageActivityEvent event) {
        return handler.stageActivity(event);
    }
}
