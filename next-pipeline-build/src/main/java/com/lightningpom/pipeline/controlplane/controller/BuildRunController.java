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
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.build.BuildRunSnapshot;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildReleasesUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildRunsUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseStepsUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildRunUseCase;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * One configuration's runs: start, poll, cancel.
 *
 * <p>Starting answers 202 with the run id rather than holding the request open for a build's lifetime - a
 * build is minutes, the request is milliseconds, and the id is what every later read is addressed by. The
 * poll carries the caller's last sequence ({@code after}) so a dropped connection resumes rather than replays;
 * the same shape the exec terminal uses, for the same reason.
 *
 * <p>{@code runnerId} is optional. Without it the platform uses the only connected runner that advertises
 * {@code build}; none or several is a 409 the operator resolves, never a silent guess about where work runs.
 *
 * <p>The view carries the transcript this instance still holds, not a promise of a complete log: the run row
 * is the record, the chunks are a convenience view, and a control plane that restarted answers the status with
 * an empty transcript.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/runs")
public class BuildRunController {

    private final StartBuildRunUseCase start;
    private final ViewBuildRunUseCase view;
    private final CancelBuildRunUseCase cancel;
    private final ListBuildRunsUseCase listRuns;
    private final StartBuildReleaseUseCase startRelease;
    private final ViewBuildReleaseUseCase viewRelease;
    private final ListBuildReleasesUseCase listReleases;
    private final ViewBuildReleaseStepsUseCase viewReleaseSteps;
    private final Clock clock;

    public BuildRunController(
            StartBuildRunUseCase start,
            ViewBuildRunUseCase view,
            CancelBuildRunUseCase cancel,
            ListBuildRunsUseCase listRuns,
            StartBuildReleaseUseCase startRelease,
            ViewBuildReleaseUseCase viewRelease,
            ListBuildReleasesUseCase listReleases,
            ViewBuildReleaseStepsUseCase viewReleaseSteps,
            Clock clock) {
        this.start = start;
        this.view = view;
        this.cancel = cancel;
        this.listRuns = listRuns;
        this.startRelease = startRelease;
        this.viewRelease = viewRelease;
        this.listReleases = listReleases;
        this.viewReleaseSteps = viewReleaseSteps;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<Accepted> start(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @RequestBody(required = false) StartRun body) {
        BuildRun run = start.start(
                caller,
                caller.tenant(),
                Uuids.repository(configId),
                body == null ? null : body.runnerId(),
                body != null && Boolean.TRUE.equals(body.push()),
                clock.instant());
        return ResponseEntity.accepted().body(new Accepted(run.id()));
    }

    /** The history drawer: recent runs without their transcripts. */
    @GetMapping
    public PageResult<RunSummaryView> runs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listRuns.page(caller, caller.tenant(), Uuids.repository(configId), PageRequest.of(current, size))
                .map(RunSummaryView::of);
    }

    @GetMapping("/{runId}")
    public RunView view(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @PathVariable String runId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "500") int limit) {
        BuildRunSnapshot snapshot =
                view.view(caller, caller.tenant(), Uuids.repository(configId), Uuids.repository(runId), after, limit);
        return RunView.of(snapshot);
    }

    @DeleteMapping("/{runId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(
            @AuthenticationPrincipal Principal caller, @PathVariable String configId, @PathVariable String runId) {
        cancel.cancel(caller, caller.tenant(), Uuids.repository(configId), Uuids.repository(runId), clock.instant());
    }

    /**
     * Ships one succeeded run's artifacts to one or more managed agents. 202 with the batch id for the same
     * reason a build start answers 202: the work outlives the request, and the id is what every later read names.
     */
    @PostMapping("/{runId}/releases")
    public ResponseEntity<ReleaseAccepted> release(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @PathVariable String runId,
            @RequestBody StartRelease body) {
        BuildReleaseBatch batch = startRelease.start(
                caller,
                caller.tenant(),
                Uuids.repository(configId),
                Uuids.repository(runId),
                new StartBuildReleaseUseCase.Request(
                        body.targets() == null
                                ? List.of()
                                : body.targets().stream()
                                        .map(target -> new StartBuildReleaseUseCase.Target(
                                                target.targetAgentId(),
                                                target.rootId(),
                                                target.path(),
                                                Boolean.TRUE.equals(target.replaceExisting())))
                                        .toList(),
                        body.preScriptId(),
                        body.postScriptId()),
                clock.instant());
        return ResponseEntity.accepted().body(new ReleaseAccepted(batch.id()));
    }

    @GetMapping("/{runId}/releases")
    public PageResult<ReleaseView> releases(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @PathVariable String runId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listReleases
                .pageForRun(
                        caller,
                        caller.tenant(),
                        Uuids.repository(configId),
                        Uuids.repository(runId),
                        PageRequest.of(current, size))
                .map(ReleaseView::of);
    }

    @GetMapping("/{runId}/releases/{releaseId}")
    public ReleaseView releaseView(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @PathVariable String runId,
            @PathVariable String releaseId) {
        return ReleaseView.of(viewRelease.view(
                caller,
                caller.tenant(),
                Uuids.repository(configId),
                Uuids.repository(runId),
                Uuids.release(releaseId)));
    }

    /**
     * The batch's structured step log, read with a cursor.
     *
     * <p>{@code targetId} narrows the read to one machine; {@code after} is the last sequence the caller
     * holds, so a poll appends rather than replays. {@code limit} is bounded by the use case.
     */
    @GetMapping("/{runId}/releases/{releaseId}/steps")
    public List<ReleaseStepView> releaseSteps(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @PathVariable String runId,
            @PathVariable String releaseId,
            @RequestParam(required = false) String targetId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "200") int limit) {
        return viewReleaseSteps
                .steps(
                        caller,
                        caller.tenant(),
                        Uuids.repository(configId),
                        Uuids.repository(runId),
                        Uuids.release(releaseId),
                        targetId == null || targetId.isBlank() ? null : Uuids.releaseTarget(targetId),
                        after,
                        limit)
                .stream()
                .map(ReleaseStepView::of)
                .toList();
    }

    /** The run's id and nothing else: the caller polls it, the answer is not a status yet. */
    /** Who runs it; omitted means "the only connected build runner". */
    /** {@code push} asks the same run to upload the tagged image after a successful build. */
    /** The release's id and nothing else: the caller polls it, the answer is not a status yet. */
    /**
     * Where to ship and what guards the landing. Every target is a managed machine, not a runner; {@code rootId}
     * names a root that machine serves and {@code path} is a directory inside it (the agent does not create it).
     * The two script ids are scripts of this tenant run on every target.
     */
    /** One machine of a release request. */
    /**
     * One release read: the request-level row and its targets.
     *
     * <p>{@code status} is the batch's four-state value ({@code RUNNING}, {@code SUCCEEDED}, {@code PARTIAL},
     * {@code FAILED}); the counts answer "success X / failure Y" without reading every target.
     */
    /** One target row: the machine, its path, its own terminal and what landed there. */
    /**
     * One step of a release batch.
     *
     * <p>{@code targetId}, {@code agentId}, {@code rootId} and {@code targetPath} are absent exactly for the
     * shared {@link BuildReleaseStepKind#PULL} rows, which belong to the batch rather than to one machine.
     */
    /** One history row: the facts the table filters on, never the transcript. */
}
