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
package com.lightningpom.identity.client;

import java.util.List;

/**
 * One poll of a script run: the row as it stands now, and the transitions after the caller's cursor.
 *
 * <p>The result fields are the command channel's digest summary - hashes and byte counts, never the output
 * text and never the argv. The shape is the one the asset-operations service already publishes, flattened:
 * the identity, the summary, the output digest, the proof and the timeline, in that order.
 */
public record CommandRunView(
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
            boolean outputIncomplete) {}
}
