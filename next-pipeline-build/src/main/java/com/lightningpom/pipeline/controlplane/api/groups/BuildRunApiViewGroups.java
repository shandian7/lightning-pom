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
package com.lightningpom.pipeline.controlplane.api.groups;

import java.util.UUID;

public final class BuildRunApiViewGroups {

    private BuildRunApiViewGroups() {}

    public record ReleaseViewIdentity(UUID id, UUID configId, UUID runId, String status) {}

    public record ReleaseViewCounts(int targetCount, int succeededCount, int failedCount) {}

    public record ReleaseViewRequest(
            UUID preScriptId,
            UUID postScriptId,
            String requestedBy,
            long requestedAtEpochMillis,
            Long finishedAtEpochMillis) {}

    public record ReleaseViewOutcome(
            int artifactCount, long artifactBytes, String failureReason, String failureDetail) {}

    public record BuildRunViewIdentity(UUID id, UUID configId, long buildNo, String status) {}

    public record BuildRunViewResult(
            Integer exitCode,
            String failureReason,
            String commitSha,
            String sourceRevision,
            boolean logTruncated,
            String runnerId) {}

    public record BuildRunViewRequest(
            String requestedBy, long requestedAtEpochMillis, Long startedAtEpochMillis, Long finishedAtEpochMillis) {}
}
