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
package com.lightningpom.system.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.system.controlplane.application.PlatformUpgradeExecutor;
import com.lightningpom.system.controlplane.application.UpdateCheckService;
import com.lightningpom.system.controlplane.application.UpgradeJobService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The upgrade centre's reads: "is there a newer release?" and "where is that upgrade now?" (P1-P2).
 *
 * <p>Both are reads; the write that starts an upgrade arrives with the executor. Authorization lives in the
 * services, the same as every other controller here.
 */
@RestController
@RequestMapping("/api/v1/updates")
public class UpdatesController {

    private final UpdateCheckService updates;
    private final UpgradeJobService jobs;
    private final PlatformUpgradeExecutor executor;

    private final Clock clock;

    public UpdatesController(
            UpdateCheckService updates, UpgradeJobService jobs, PlatformUpgradeExecutor executor, Clock clock) {
        this.updates = updates;
        this.jobs = jobs;
        this.executor = executor;
        this.clock = clock;
    }

    @GetMapping("/check")
    public UpdateCheckService.CheckView check(@AuthenticationPrincipal Principal caller) {
        return updates.check(caller, clock.instant());
    }

    /**
     * Starts the platform's own upgrade - the one write that touches the running process. It answers with the
     * job it opened, not with the outcome: the install ends by restarting this process, so a response that
     * waited for the result would never be delivered. The console polls the job to learn how it went.
     *
     * <p>The downgrade answer rides on the same route: absent body means "no", so a target older than the
     * running version is refused exactly as before; {@code force} plus an echo of the running version opens
     * the explicit downgrade channel the executor enforces.
     */
    public record StartUpgradeBody(Boolean force, String confirmCurrentVersion) {

        boolean forced() {
            return Boolean.TRUE.equals(force);
        }
    }

    @PostMapping("/platform/jobs")
    public UpgradeJobService.JobView start(
            @AuthenticationPrincipal Principal caller, @RequestBody(required = false) StartUpgradeBody body) {
        StartUpgradeBody answer = body == null ? new StartUpgradeBody(null, null) : body;
        return executor.start(
                caller,
                new PlatformUpgradeExecutor.DowngradeConfirmation(
                        answer.forced(), String.valueOf(answer.confirmCurrentVersion())));
    }

    /** The progress face: one row per attempt, newest first. */
    @GetMapping("/jobs")
    public List<UpgradeJobService.JobView> jobs(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(defaultValue = "PLATFORM") String target,
            @RequestParam(defaultValue = "20") int limit) {
        return jobs.list(caller, target, limit);
    }

    @GetMapping("/jobs/{id}")
    public UpgradeJobService.JobView job(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        return jobs.view(caller, UUID.fromString(id));
    }
}
