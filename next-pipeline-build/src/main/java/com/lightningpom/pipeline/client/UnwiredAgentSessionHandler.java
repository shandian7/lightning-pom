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

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The agent session broker, reached over HTTP in the service that owns the sessions.
 *
 * <p>The sessions live in the access-gateway service; the pipeline service only needs to hear three
 * things: that a stage ended, that an agent came back, and what a runner says it is still running. The
 * listeners are registered rather than polled, so the broker pushes the news to whoever asked for it.
 *
 * <p>A listener cannot travel in a request body: it is behaviour, not data. So each registration states
 * the address the broker should call back on, and this module publishes a small controller that receives
 * those calls and hands them to the listener the platform wired here.
 */
public final class UnwiredAgentSessionHandler implements AgentSessionHandler {

    /** The service that owns the sessions. */
    private static final String SERVICE = "access-gateway";

    /** Where this service receives the broker's callbacks. */
    public static final String CALLBACK_PATH = "/internal/callbacks/agent-session-handler";

    /** The door for the stage-exit news. */
    private static final String STAGE_EXIT_ACKS = "/internal/agent-session-handler/stage-exit-acks";

    /** The door for the reconnect news. */
    private static final String AGENT_RECONNECTS = "/internal/agent-session-handler/agent-reconnects";

    /** The door for the activity a runner reports. */
    private static final String STAGE_ACTIVITIES = "/internal/agent-session-handler/stage-activities";

    private final RestClient http;
    private final String callbackUrl;
    private volatile BiConsumer<AgentRecord, StageExitAck> stageExitAcks = (agent, ack) -> {};
    private volatile Consumer<AgentRecord> agentReconnects = agent -> {};
    private volatile BiFunction<AgentRecord, StageActivity, StageActivityAck> stageActivities = (agent, activity) ->
            new StageActivityAck(activity.activityId(), activity.stages().size(), 0, true, List.of());

    /**
     * @param callbackUrl the address the broker calls back on, without the event name
     */
    public UnwiredAgentSessionHandler(RestClient.Builder builder, String baseUrl, String callbackUrl) {
        this.callbackUrl = callbackUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void stageExitAcks(BiConsumer<AgentRecord, StageExitAck> consumer) {
        this.stageExitAcks = consumer == null ? (agent, ack) -> {} : consumer;
        register(STAGE_EXIT_ACKS, "AgentSessionHandler.stageExitAcks");
    }

    @Override
    public void agentReconnects(Consumer<AgentRecord> consumer) {
        this.agentReconnects = consumer == null ? agent -> {} : consumer;
        register(AGENT_RECONNECTS, "AgentSessionHandler.agentReconnects");
    }

    @Override
    public void stageActivities(BiFunction<AgentRecord, StageActivity, StageActivityAck> listener) {
        this.stageActivities = listener == null ? (agent, activity) -> idle(activity) : listener;
        register(STAGE_ACTIVITIES, "AgentSessionHandler.stageActivities");
    }

    /** The broker says a stage ended: the cancellation that was waiting for it may now be answered. */
    public void stageExitAck(StageExitAckEvent event) {
        stageExitAcks.accept(event.agent(), event.ack());
    }

    /** The broker says an agent came back: whatever it was running has to be reconciled. */
    public void agentReconnect(AgentReconnectEvent event) {
        agentReconnects.accept(event.agent());
    }

    /**
     * The broker relays what a runner says it is still running. The answer travels back in the response
     * body, because a runner waits for the acknowledgement before it treats the report as read.
     */
    public StageActivityAck stageActivity(StageActivityEvent event) {
        return stageActivities.apply(event.agent(), event.activity());
    }

    private void register(String path, String operation) {
        RemoteCall.call(
                SERVICE,
                operation,
                () -> http.post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ListenerRequest(callbackUrl))
                        .retrieve()
                        .toBodilessEntity());
    }

    /** The answer to an activity report that nobody is listening for: the machine holds nothing. */
    private static StageActivityAck idle(StageActivity activity) {
        return new StageActivityAck(activity.activityId(), activity.stages().size(), 0, true, List.of());
    }

    /**
     * The body of one listener registration: the address the broker calls back on.
     *
     * <p>A listener cannot be asked for over a request and answered over the same request, so the caller
     * states where the news should arrive and the broker keeps that address.
     */
    public record ListenerRequest(String callbackUrl) {}

    /** The stage-exit callback's body: the machine it happened on and the acknowledgement itself. */
    public record StageExitAckEvent(AgentRecord agent, StageExitAck ack) {}

    /** The reconnect callback's body: the machine that came back. */
    public record AgentReconnectEvent(AgentRecord agent) {}

    /** The activity callback's body: the machine and the report it sent. */
    public record StageActivityEvent(AgentRecord agent, StageActivity activity) {}

    @Override
    public String toString() {
        return "AgentSessionHandler[" + SERVICE + "]";
    }
}
