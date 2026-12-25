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

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * The agent session broker, as the pipeline service sees it.
 *
 * <p>The sessions themselves live in the access-gateway service; the pipeline service only needs to hear
 * three things: that a stage ended, that an agent came back, and what a runner says it is still running.
 * The listeners are registered rather than polled, so the broker pushes the news to whoever asked for it.
 */
public interface AgentSessionHandler {

    /** Registers the listener for stages that reported their exit. */
    void stageExitAcks(BiConsumer<AgentRecord, StageExitAck> consumer);

    /** Registers the listener for agents that reconnected. */
    void agentReconnects(Consumer<AgentRecord> consumer);

    /** Registers the listener for the activity a runner reports while it works. */
    void stageActivities(BiFunction<AgentRecord, StageActivity, StageActivityAck> listener);
}
