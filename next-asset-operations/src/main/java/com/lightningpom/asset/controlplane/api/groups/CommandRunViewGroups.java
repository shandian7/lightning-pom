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
package com.lightningpom.asset.controlplane.api.groups;

import com.lightningpom.asset.controlplane.controller.CommandRunView.Transition;
import java.util.List;

public final class CommandRunViewGroups {

    private CommandRunViewGroups() {}

    public record CmdRunViewIdentity(String runId, String agentId, String commandId, String scriptId) {}

    public record CmdRunViewSummary(String status, String failureReason, Integer exitCode) {}

    public record CmdRunViewOutput(
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete) {}

    public record CmdRunViewProof(
            boolean environmentDropped,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField) {}

    public record CmdRunViewTimeline(
            long createdAtEpochMillis,
            Long startedAtEpochMillis,
            Long finishedAtEpochMillis,
            List<Transition> events) {}
}
