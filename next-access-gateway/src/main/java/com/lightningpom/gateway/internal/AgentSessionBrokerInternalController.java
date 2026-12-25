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

import com.lightningpom.controlplane.session.ServiceSessionListener;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.protocol.ServiceRuntimeReport;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

/**
 * The agent session doors, as the client services register their listeners.
 *
 * <p>A listener is behaviour and cannot travel in a request body, so a caller states the address the
 * broker should call back on. This controller registers a listener on the owning {@link AgentSessionHandler}
 * that forwards each event to that address. The caller publishes the receiving controller in its own
 * package; the two share only the event shapes, which are the platform's protocol records.
 *
 * <p>These are internal routes. The deployment must keep them off the public edge: the registration is
 * trusted to state a callback address, and a caller that could reach it could redirect session events.
 */
@RestController
public class AgentSessionBrokerInternalController {

    private final AgentSessionHandler sessions;
    private final RestClient http;

    public AgentSessionBrokerInternalController(AgentSessionHandler sessions, RestClient.Builder builder) {
        this.sessions = sessions;
        this.http = builder.build();
    }

    /** Registers the service-domain listener that mirrors authenticated agents and runtime reports. */
    @PostMapping("/internal/agent-session-broker/service-listener")
    public void serviceListener(@RequestBody ListenerRequest request) {
        String callback = require(request.callbackUrl());
        sessions.serviceListener(new ServiceSessionListener() {
            @Override
            public void authenticated(TenantId tenant, AgentId agentId) {
                post(callback + "/authenticated", new AuthenticatedEvent(tenant.toString(), agentId.toString()));
            }

            @Override
            public void runtimeReport(TenantId tenant, ServiceRuntimeReport report) {
                post(callback + "/runtime-report", new RuntimeReportEvent(tenant.toString(), report));
            }
        });
    }

    /** Registers the listener told when an agent comes back. */
    @PostMapping("/internal/agent-session-handler/agent-reconnects")
    public void agentReconnects(@RequestBody ListenerRequest request) {
        String callback = require(request.callbackUrl());
        sessions.agentReconnects((Consumer<AgentRecord>) agent -> post(callback + "/agent-reconnects", agent));
    }

    /** Registers the listener told when a stage ends. */
    @PostMapping("/internal/agent-session-handler/stage-exit-acks")
    public void stageExitAcks(@RequestBody ListenerRequest request) {
        String callback = require(request.callbackUrl());
        sessions.stageExitAcks((BiConsumer<AgentRecord, StageExitAck>)
                (agent, ack) -> post(callback + "/stage-exit-acks", new ExitAckEvent(agent, ack)));
    }

    /** Registers the listener that acknowledges a runner's activity report. */
    @PostMapping("/internal/agent-session-handler/stage-activities")
    public void stageActivities(@RequestBody ListenerRequest request) {
        String callback = require(request.callbackUrl());
        sessions.stageActivities((BiFunction<AgentRecord, StageActivity, StageActivityAck>) (agent, activity) -> {
            StageActivityEvent event = new StageActivityEvent(agent, activity);
            try {
                return http.post()
                        .uri(callback + "/stage-activities")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(event)
                        .retrieve()
                        .body(StageActivityAck.class);
            } catch (RuntimeException refused) {
                // A peer that cannot answer gets the neutral acknowledgement: the runner must not wait on
                // a service that is down, and the report is still delivered to the domain listeners here.
                return new StageActivityAck(
                        activity.activityId(), activity.stages().size(), 0, true, List.of());
            }
        });
    }

    private void post(String uri, Object body) {
        try {
            http.post()
                    .uri(uri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException refused) {
            // Callbacks are best-effort: a peer restarting must not break the session that produced the event.
            System.getLogger(AgentSessionBrokerInternalController.class.getName())
                    .log(System.Logger.Level.WARNING, "an agent-session callback could not be delivered: " + uri);
        }
    }

    private static String require(String callbackUrl) {
        if (callbackUrl == null || callbackUrl.isBlank()) {
            throw new IllegalArgumentException("a listener registration needs a callback URL");
        }
        return callbackUrl.endsWith("/") ? callbackUrl.substring(0, callbackUrl.length() - 1) : callbackUrl;
    }

    /** The body of one listener registration: the address the broker calls back on. */
    public record ListenerRequest(String callbackUrl) {}

    /** An authenticated agent, in the shape the service-domain callback reads. */
    public record AuthenticatedEvent(String tenant, String agentId) {}

    /** A runtime report, in the shape the service-domain callback reads. */
    public record RuntimeReportEvent(String tenant, ServiceRuntimeReport report) {}

    /** A stage-exit acknowledgement, in the shape the pipeline callback reads. */
    public record ExitAckEvent(AgentRecord agent, StageExitAck ack) {}

    /** A runner's activity report, in the shape the pipeline callback reads. */
    public record StageActivityEvent(AgentRecord agent, StageActivity activity) {}
}
