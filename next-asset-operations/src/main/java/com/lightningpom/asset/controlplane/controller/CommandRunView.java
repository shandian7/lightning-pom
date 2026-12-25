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
package com.lightningpom.asset.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.asset.controlplane.api.groups.CommandRunViewGroups.CmdRunViewIdentity;
import com.lightningpom.asset.controlplane.api.groups.CommandRunViewGroups.CmdRunViewOutput;
import com.lightningpom.asset.controlplane.api.groups.CommandRunViewGroups.CmdRunViewProof;
import com.lightningpom.asset.controlplane.api.groups.CommandRunViewGroups.CmdRunViewSummary;
import com.lightningpom.asset.controlplane.api.groups.CommandRunViewGroups.CmdRunViewTimeline;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunEvent;
import com.lightningpom.asset.core.command.CommandRunSnapshot;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.util.List;

/**
 * One poll of a command or script run: the row as it stands now and the transitions after the caller's
 * cursor. The result fields are the command channel's digest summary; no argv or output text is carried.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record CommandRunView(
        @JsonUnwrapped CmdRunViewIdentity identity,
        @JsonUnwrapped CmdRunViewSummary summary,
        @JsonUnwrapped CmdRunViewOutput output,
        @JsonUnwrapped CmdRunViewProof proof,
        @JsonUnwrapped CmdRunViewTimeline timeline) {
    public CommandRunView(
            String runId,
            String agentId,
            String commandId,
            String scriptId,
            String status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            boolean environmentDropped,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField,
            long createdAtEpochMillis,
            Long startedAtEpochMillis,
            Long finishedAtEpochMillis,
            List<Transition> events) {
        this(
                new CmdRunViewIdentity(runId, agentId, commandId, scriptId),
                new CmdRunViewSummary(status, failureReason, exitCode),
                new CmdRunViewOutput(stdoutSha256, stdoutBytes, stderrSha256, stderrBytes, truncated, outputIncomplete),
                new CmdRunViewProof(
                        environmentDropped,
                        policyId,
                        cwdRootId,
                        cwdRelative,
                        envNames,
                        envSha256,
                        refusalCode,
                        refusalField),
                new CmdRunViewTimeline(createdAtEpochMillis, startedAtEpochMillis, finishedAtEpochMillis, events));
    }

    public String runId() {
        return identity.runId();
    }

    public String agentId() {
        return identity.agentId();
    }

    public String commandId() {
        return identity.commandId();
    }

    public String scriptId() {
        return identity.scriptId();
    }

    public String status() {
        return summary.status();
    }

    public String failureReason() {
        return summary.failureReason();
    }

    public Integer exitCode() {
        return summary.exitCode();
    }

    public String stdoutSha256() {
        return output.stdoutSha256();
    }

    public int stdoutBytes() {
        return output.stdoutBytes();
    }

    public String stderrSha256() {
        return output.stderrSha256();
    }

    public int stderrBytes() {
        return output.stderrBytes();
    }

    public boolean truncated() {
        return output.truncated();
    }

    public boolean outputIncomplete() {
        return output.outputIncomplete();
    }

    public boolean environmentDropped() {
        return proof.environmentDropped();
    }

    public String policyId() {
        return proof.policyId();
    }

    public String cwdRootId() {
        return proof.cwdRootId();
    }

    public String cwdRelative() {
        return proof.cwdRelative();
    }

    public List<String> envNames() {
        return proof.envNames();
    }

    public String envSha256() {
        return proof.envSha256();
    }

    public String refusalCode() {
        return proof.refusalCode();
    }

    public String refusalField() {
        return proof.refusalField();
    }

    public long createdAtEpochMillis() {
        return timeline.createdAtEpochMillis();
    }

    public Long startedAtEpochMillis() {
        return timeline.startedAtEpochMillis();
    }

    public Long finishedAtEpochMillis() {
        return timeline.finishedAtEpochMillis();
    }

    public List<Transition> events() {
        return timeline.events();
    }

    public static CommandRunView of(CommandRunSnapshot snapshot) {
        CommandRun run = snapshot.run();
        return new CommandRunView(
                new CmdRunViewIdentity(
                        run.id().toString(),
                        run.agent().value().toString(),
                        run.commandId(),
                        run.scriptId() == null ? null : run.scriptId().toString()),
                new CmdRunViewSummary(run.status().name(), run.failureReason(), run.exitCode()),
                new CmdRunViewOutput(
                        run.stdoutSha256(),
                        run.stdoutBytes(),
                        run.stderrSha256(),
                        run.stderrBytes(),
                        run.truncated(),
                        run.outputIncomplete()),
                new CmdRunViewProof(
                        run.environmentDropped(),
                        // What decided and under which directory and environment: a reader of this row can see
                        // that a command ran without walking the audit trail first. Null means no proof reported.
                        run.policyId(),
                        run.cwdRootId(),
                        run.cwdRelative(),
                        run.envNames(),
                        run.envSha256(),
                        run.refusalCode(),
                        run.refusalField()),
                new CmdRunViewTimeline(
                        run.createdAt().toEpochMilli(),
                        ViewTimes.epochMilli(run.startedAt()),
                        ViewTimes.epochMilli(run.finishedAt()),
                        snapshot.events().stream().map(Transition::of).toList()));
    }

    /** One state transition; {@code sequence} is the caller's next {@code after} value. */
    public record Transition(
            long sequence,
            String status,
            long atEpochMillis,
            Integer exitCode,
            String failureReason,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete) {

        static Transition of(CommandRunEvent event) {
            return new Transition(
                    event.sequence(),
                    event.status().name(),
                    event.at().toEpochMilli(),
                    event.exitCode(),
                    event.failureReason(),
                    event.stdoutSha256(),
                    event.stdoutBytes(),
                    event.stderrSha256(),
                    event.stderrBytes(),
                    event.truncated(),
                    event.outputIncomplete());
        }
    }
}
