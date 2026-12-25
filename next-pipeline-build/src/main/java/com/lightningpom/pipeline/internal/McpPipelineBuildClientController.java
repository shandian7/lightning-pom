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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The build half the MCP tools expose.
 *
 * <p>Starting a build configuration and publishing a succeeded run to an agent path: the two questions a
 * tool asks about a build on somebody's behalf, answered by the service that owns the builds.
 */
@RestController
@RequestMapping("/internal/mcp-pipeline-build-client")
public class McpPipelineBuildClientController {

    private final StartBuildRunUseCase startRun;
    private final StartBuildReleaseUseCase startRelease;
    private final Clock clock;

    public McpPipelineBuildClientController(
            StartBuildRunUseCase startRun, StartBuildReleaseUseCase startRelease, Clock clock) {
        this.startRun = startRun;
        this.startRelease = startRelease;
        this.clock = clock;
    }

    /** Starts one build configuration. */
    @PostMapping("/start-build-run")
    public BuildRunAccepted startBuildRun(@RequestBody StartRunRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID configId = InternalCaller.id(request.configId(), "configId");
        Instant now = request.now() == null ? clock.instant() : InternalCaller.instant(request.now());
        var run = InternalCaller.call(
                () -> startRun.start(caller, tenant, configId, request.requestedRunnerId(), false, now));
        return new BuildRunAccepted(run.id());
    }

    /** Publishes one succeeded build run to the given agent paths. */
    @PostMapping("/start-build-release")
    public ReleaseAccepted startBuildRelease(@RequestBody StartReleaseRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID configId = InternalCaller.id(request.configId(), "configId");
        UUID runId = InternalCaller.id(request.runId(), "runId");
        Instant now = request.now() == null ? clock.instant() : InternalCaller.instant(request.now());
        List<StartBuildReleaseUseCase.Target> targets = request.targets() == null
                ? List.of()
                : request.targets().stream()
                        .map(target -> new StartBuildReleaseUseCase.Target(
                                target.targetAgentId(),
                                target.rootId(),
                                target.targetPath(),
                                Boolean.TRUE.equals(target.replaceExisting())))
                        .toList();
        var batch = InternalCaller.call(() -> startRelease.start(
                caller, tenant, configId, runId, new StartBuildReleaseUseCase.Request(targets, null, null), now));
        return new ReleaseAccepted(batch.id());
    }

    /** The start's request: who asks, which configuration and which runner. */
    public record StartRunRequest(
            String callerId, String tenantId, String configId, String requestedRunnerId, String now) {}

    /** The release's request: who asks, which run of which configuration, and where the artifacts land. */
    public record StartReleaseRequest(
            String callerId, String tenantId, String configId, String runId, List<TargetView> targets, String now) {}

    /** One place a release is published to. */
    public record TargetView(UUID targetAgentId, String rootId, String targetPath, Boolean replaceExisting) {}

    /** The answer to a build start: the run that was created. */
    public record BuildRunAccepted(UUID runId) {}

    /** The answer to a release: the batch that was filed. */
    public record ReleaseAccepted(UUID batchId) {}
}
