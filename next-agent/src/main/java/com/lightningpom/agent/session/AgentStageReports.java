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
package com.lightningpom.agent.session;

import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The reports the control plane reconciles against: one host sample, the stages this machine is still running
 * (including an empty list), and the read-only log line for its confirmation.
 */
final class AgentStageReports {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private final AgentFrameSender sender;
    private final AgentBuildWorker build;
    private final Set<String> running;
    private final Map<String, CommandAbort> commandStops;

    AgentStageReports(
            AgentFrameSender sender,
            AgentBuildWorker build,
            Set<String> running,
            Map<String, CommandAbort> commandStops) {
        this.sender = sender;
        this.build = build;
        this.running = running;
        this.commandStops = commandStops;
    }

    /** Sends one host resource sample; a lost frame costs one interval and the next sample replaces it. */
    void nodeMetrics(NodeMetrics metrics) {
        sender.send(MsgType.NODE_METRICS, metrics);
    }

    /**
     * Reports what this machine is still running, including nothing. Sent after the handshake and after each
     * heartbeat: the empty list is a fact the control plane can only learn if it is said out loud, and a
     * process the platform has already written off is otherwise invisible to it.
     */
    void stageActivity() {
        List<StageActivityEntry> stages = new ArrayList<>();
        StageActivityEntry build = this.build.activity();
        if (build != null) {
            stages.add(build);
        }
        for (String commandId : running) {
            CommandAbort stop = commandStops.get(commandId);
            stages.add(
                    stop == null
                            ? StageActivityEntry.of(StageActivityKind.SCRIPT, commandId)
                            : new StageActivityEntry(
                                    StageActivityKind.SCRIPT,
                                    commandId,
                                    stop.runId(),
                                    stop.stageRunId(),
                                    stop.attempt(),
                                    stop.ackToken()));
        }
        sender.send(MsgType.STAGE_ACTIVITY, new StageActivity(UUID.randomUUID().toString(), stages));
    }

    /**
     * The platform's confirmation of one report. It carries nothing this machine has to act on - a stop
     * requested there arrives as the cancel frame it already knows - so it is read for the log only. A lost
     * ack costs one interval; the next report repeats the same facts.
     */
    void activityAck(StageActivityAck ack) {
        LOG.log(
                System.Logger.Level.DEBUG,
                "stage activity {0} read: {1} reported, {2} known, idle={3}, stops={4}",
                ack.activityId(),
                ack.reported(),
                ack.confirmed(),
                ack.idle(),
                ack.stopRequested().size());
    }
}
