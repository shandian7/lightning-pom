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
package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure state-machine rules shared by the executor, reconciler and tests. */
public final class PipelineState {

    private static final Map<PipelineRunStatus, Set<PipelineRunStatus>> RUN_TRANSITIONS =
            new EnumMap<>(PipelineRunStatus.class);
    private static final Map<PipelineStageStatus, Set<PipelineStageStatus>> STAGE_TRANSITIONS =
            new EnumMap<>(PipelineStageStatus.class);

    static {
        RUN_TRANSITIONS.put(
                PipelineRunStatus.QUEUED,
                Set.of(
                        PipelineRunStatus.RUNNING,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.ABNORMAL));
        RUN_TRANSITIONS.put(
                PipelineRunStatus.RUNNING,
                Set.of(
                        PipelineRunStatus.PAUSED,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.SUCCEEDED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.PARTIAL,
                        PipelineRunStatus.ABNORMAL));
        RUN_TRANSITIONS.put(
                PipelineRunStatus.PAUSED,
                Set.of(
                        PipelineRunStatus.RUNNING,
                        PipelineRunStatus.CANCELLING,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.ABNORMAL));
        RUN_TRANSITIONS.put(
                PipelineRunStatus.CANCELLING,
                Set.of(
                        PipelineRunStatus.CANCELLED,
                        PipelineRunStatus.FAILED,
                        PipelineRunStatus.PARTIAL,
                        PipelineRunStatus.ABNORMAL));
        STAGE_TRANSITIONS.put(
                PipelineStageStatus.PENDING,
                Set.of(PipelineStageStatus.QUEUED, PipelineStageStatus.SKIPPED, PipelineStageStatus.CANCELLED));
        STAGE_TRANSITIONS.put(
                PipelineStageStatus.QUEUED,
                // FAILED is a legal move from QUEUED: a stage whose build config or release target has gone
                // fails when the executor resolves it, before any process exists to start.
                Set.of(
                        PipelineStageStatus.RUNNING,
                        PipelineStageStatus.SKIPPED,
                        PipelineStageStatus.CANCELLED,
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.ABNORMAL,
                        PipelineStageStatus.WAITING_APPROVAL));
        STAGE_TRANSITIONS.put(
                PipelineStageStatus.RUNNING,
                Set.of(
                        PipelineStageStatus.SUCCEEDED,
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.CANCELLED,
                        PipelineStageStatus.PARTIAL,
                        // A running BUILD whose runner answers UP_TO_DATE ends SKIPPED, not SUCCEEDED: no
                        // command ran, and the timeline must say so.
                        PipelineStageStatus.SKIPPED,
                        PipelineStageStatus.ABNORMAL));
        STAGE_TRANSITIONS.put(
                PipelineStageStatus.WAITING_APPROVAL,
                Set.of(
                        PipelineStageStatus.SUCCEEDED,
                        PipelineStageStatus.FAILED,
                        PipelineStageStatus.CANCELLED,
                        PipelineStageStatus.ABNORMAL));
    }

    private PipelineState() {}

    public static boolean canRunTransition(PipelineRunStatus from, PipelineRunStatus to) {
        return from != null
                && to != null
                && RUN_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public static boolean canStageTransition(PipelineStageStatus from, PipelineStageStatus to) {
        return from != null
                && to != null
                && STAGE_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * The statuses a stage row may be in for {@code target} to be a legal move. Empty when {@code target} is not
     * a destination at all - a QUEUED or RUNNING row is written by the start path, never by a finish.
     *
     * <p>Storage reads this so the allowed table is enforced where the row lives, not only in the caller that
     * happens to have loaded it first: a stale executor holding a terminal row must not be able to move it again.
     */
    public static Set<PipelineStageStatus> stageSourcesFor(PipelineStageStatus target) {
        Set<PipelineStageStatus> sources = EnumSet.noneOf(PipelineStageStatus.class);
        STAGE_TRANSITIONS.forEach((from, targets) -> {
            if (targets.contains(target)) {
                sources.add(from);
            }
        });
        return sources;
    }

    /** The run-level sibling of {@link #stageSourcesFor(PipelineStageStatus)}. */
    public static Set<PipelineRunStatus> runSourcesFor(PipelineRunStatus target) {
        Set<PipelineRunStatus> sources = EnumSet.noneOf(PipelineRunStatus.class);
        RUN_TRANSITIONS.forEach((from, targets) -> {
            if (targets.contains(target)) {
                sources.add(from);
            }
        });
        return sources;
    }

    /** Implements FR-10's priority order; notification delivery failure is applied by the caller afterwards. */
    public static PipelineRunStatus summarize(List<PipelineStageRun> stages, boolean cancelRequested) {
        if (stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.ABNORMAL)) {
            return PipelineRunStatus.ABNORMAL;
        }
        if (stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.FAILED)) {
            return PipelineRunStatus.FAILED;
        }
        if (cancelRequested) {
            return stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.PARTIAL)
                    ? PipelineRunStatus.PARTIAL
                    : PipelineRunStatus.CANCELLED;
        }
        if (stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.PARTIAL)) {
            return PipelineRunStatus.PARTIAL;
        }
        boolean allTerminal = stages.stream().allMatch(stage -> stage.status().isTerminal());
        // A CANCELLED row can arrive without a run-level cancel request (an external build or delivery was
        // stopped). It ranks above SUCCEEDED but only once every row is terminal; before that the run is
        // still moving and must not report a verdict.
        if (stages.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.CANCELLED)) {
            return allTerminal ? PipelineRunStatus.CANCELLED : PipelineRunStatus.RUNNING;
        }
        return allTerminal
                        && stages.stream()
                                .allMatch(stage -> stage.status() == PipelineStageStatus.SUCCEEDED
                                        || stage.status() == PipelineStageStatus.SKIPPED)
                ? PipelineRunStatus.SUCCEEDED
                : PipelineRunStatus.RUNNING;
    }

    public static boolean failureLike(List<PipelineStageRun> stages) {
        return stages.stream()
                .anyMatch(stage ->
                        stage.status() == PipelineStageStatus.FAILED || stage.status() == PipelineStageStatus.PARTIAL);
    }

    /** A failed or partial stage blocks later ON_SUCCESS work only when its own policy is STOP. */
    public static boolean stoppedByFailure(List<PipelineStageSnapshot> definitions, List<PipelineStageRun> stageRuns) {
        Map<String, PipelineFailurePolicy> policies = new HashMap<>();
        for (PipelineStageSnapshot definition : definitions) {
            policies.put(definition.stageKey(), definition.failurePolicy());
        }
        return stageRuns.stream()
                .filter(stage ->
                        stage.status() == PipelineStageStatus.FAILED || stage.status() == PipelineStageStatus.PARTIAL)
                .anyMatch(stage -> policies.getOrDefault(stage.stageKey(), PipelineFailurePolicy.STOP)
                        == PipelineFailurePolicy.STOP);
    }

    public static boolean eligible(
            PipelineStageSnapshot stage, boolean failureLike, boolean stoppedByFailure, boolean cancelRequested) {
        if (cancelRequested || !stage.enabled()) {
            return false;
        }
        return switch (stage.runIf()) {
            case ON_SUCCESS -> !stoppedByFailure;
            case ON_FAILURE -> failureLike;
            case ALWAYS -> true;
        };
    }
}
