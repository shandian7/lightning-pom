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
package com.lightningpom.system.internal;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import com.lightningpom.system.controlplane.application.UpgradeJobService;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The upgrade job ledger, as the asset-operations service writes it from an agent's progress frames.
 *
 * <p>The ledger lives with the upgrade centre, so the caller folds a machine's report in here rather than
 * keeping a second copy. The caller's identity travels in headers because the owner is the one that
 * authorizes the write: a progress report from an account that may not touch this tenant's machines is
 * refused here, not at the caller. A null caller is the observer folding a frame, which the domain service
 * already treats as the platform's own actor.
 */
@RestController
@RequestMapping("/internal/upgrade-job-service")
public class UpgradeJobServiceInternalController {

    private final UpgradeJobService jobs;

    public UpgradeJobServiceInternalController(UpgradeJobService jobs) {
        this.jobs = jobs;
    }

    /** Opens the agent job for an attempt that already exists in the upgrade ledger. */
    @PostMapping("/start-agent-job")
    public void startAgentJob(@RequestHeader HttpHeaders headers, @RequestBody UpgradeJobRequest request) {
        Principal caller = InternalCallers.optionalPrincipal(headers);
        InternalCallers.authorized(caller == null ? system() : caller, () -> {
            jobs.startAgentJob(
                    caller,
                    request.tenantId(),
                    request.agentId(),
                    request.jobId(),
                    request.fromVersion(),
                    request.toVersion(),
                    request.packageName(),
                    request.packageSha256());
            return null;
        });
    }

    /** Moves a job to a stage as the executor reports progress. */
    @PostMapping("/advance")
    public void advance(@RequestBody UpgradeProgressRequest request) {
        jobs.advance(request.jobId(), request.stage(), request.percent(), request.detail());
    }

    /** The actor a frame with no caller is recorded under: the platform itself, not an invented account. */
    private static Principal system() {
        return new Principal("system:agent-upgrade", com.lightningpom.core.TenantId.STANDALONE, java.util.Set.of());
    }

    /** The body of one agent upgrade job request. */
    public record UpgradeJobRequest(
            String tenantId,
            String agentId,
            UUID jobId,
            String fromVersion,
            String toVersion,
            String packageName,
            String packageSha256) {}

    /** The body of one upgrade progress report. */
    public record UpgradeProgressRequest(UUID jobId, UpgradeStage stage, int percent, String detail) {}
}
