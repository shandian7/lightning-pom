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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.application.BuildReleaseRollbackRunner;
import com.lightningpom.pipeline.core.usecase.RollbackBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.RollbackBuildReleaseUseCase.RollbackRequest;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's undo door for a release.
 *
 * <p>The path is flat, like the cancel's: a rollback names the release it undoes, not the run or the
 * configuration that led to it, and the console already holds that id from the release history it read.
 *
 * <p>The request names the targets and echoes them back. The echo is what separates "take this release
 * back" from "take those three machines back" on a screen where the machines are small - and the answer
 * is a 202, because the work happens afterwards and the file may be in flight when the request lands.
 */
@RestController
@RequestMapping("/api/v1/build-releases")
public class BuildReleaseRollbackController {

    private final RollbackBuildReleaseUseCase rollback;
    private final BuildReleaseRollbackRunner runner;
    private final Clock clock;

    public BuildReleaseRollbackController(
            RollbackBuildReleaseUseCase rollback, BuildReleaseRollbackRunner runner, Clock clock) {
        this.rollback = rollback;
        this.runner = runner;
        this.clock = clock;
    }

    @PostMapping("/{id}/rollback")
    public ResponseEntity<RollbackView> rollback(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) RollbackBody body) {
        RollbackRequest request =
                new RollbackRequest(body == null ? List.of() : body.targetIds(), body == null ? "" : body.confirm());
        BuildReleaseRollback row =
                rollback.rollback(caller, caller.tenant(), Uuids.release(id), request, clock.instant());
        runner.dispatch(row, caller);
        return ResponseEntity.accepted().body(RollbackView.of(row));
    }

    @GetMapping("/{id}/rollbacks")
    public ResponseEntity<PageResult<RollbackView>> history(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int current,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<BuildReleaseRollback> page =
                rollback.history(caller, caller.tenant(), Uuids.release(id), PageRequest.of(current, size));
        return ResponseEntity.ok(page.map(RollbackView::of));
    }

    /** What the operator asked for: the targets, and the echo that proves they meant them. */
    public record RollbackBody(List<UUID> targetIds, String confirm) {}

    /** One rollback as the console reads it. */
    public record RollbackView(
            UUID id,
            UUID batchId,
            String status,
            int targetCount,
            int succeededCount,
            int failedCount,
            String requestedBy,
            long requestedAtEpochMillis,
            Long finishedAtEpochMillis) {

        public static RollbackView of(BuildReleaseRollback row) {
            return new RollbackView(
                    row.id(),
                    row.batchId(),
                    row.status().name(),
                    row.targetCount(),
                    row.succeededCount(),
                    row.failedCount(),
                    row.requestedBy(),
                    row.requestedAt().toEpochMilli(),
                    ViewTimes.epochMilli(row.finishedAt()));
        }
    }
}
