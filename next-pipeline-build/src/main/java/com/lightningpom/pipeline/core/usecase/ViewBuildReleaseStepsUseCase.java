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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseNotFoundException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepEntry;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The structured step log of one release batch, read with a cursor.
 *
 * <p>The scope is the same as the batch's own read: another tenant, configuration, run or batch answers 404,
 * so a step route cannot be used to probe ids across those boundaries. An optional {@code targetId} filters
 * one machine's lines and must belong to the batch for the same reason.
 *
 * <p>The read is bounded here so a caller cannot ask for the whole log in one response, and the ceiling is
 * {@link PageRequest}'s: a step log is a list like any other, and a platform with one page size has one answer
 * to "how much may I have". A request past the ceiling is refused rather than capped. The rows are few by
 * construction ({@link BuildReleaseStep#MAX_STEPS_PER_BATCH}), but a cursor is still the shape because the
 * console polls while the release runs and must append rather than replay.
 */
public final class ViewBuildReleaseStepsUseCase {

    private static final int DEFAULT_LIMIT = 200;

    /** The ceiling on one step read: {@link PageRequest}'s own, the number every list read in the platform uses. */
    private static final int MAX_LIMIT = PageRequest.MAX_SIZE;

    private final BuildReleaseStore releases;
    private final BuildConfigStore configs;
    private final BuildReleaseStepStore steps;

    public ViewBuildReleaseStepsUseCase(BuildReleaseStore releases, BuildReleaseStepStore steps) {
        this(releases, null, steps);
    }

    public ViewBuildReleaseStepsUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, BuildReleaseStepStore steps) {
        this.releases = releases;
        this.configs = configs;
        this.steps = steps;
    }

    public List<BuildReleaseStepEntry> steps(
            Principal caller,
            TenantId tenant,
            UUID configId,
            UUID runId,
            UUID releaseId,
            UUID targetId,
            long afterSequence,
            int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        BuildReleaseBatch batch = releases.findBatch(tenant, releaseId)
                .filter(found ->
                        found.configId().equals(configId) && found.runId().equals(runId))
                .orElseThrow(() -> new BuildReleaseNotFoundException(
                        "no release " + releaseId + " of run " + runId + " in this tenant"));
        if (configs != null) {
            BuildConfig config = configs.find(tenant, configId)
                    .orElseThrow(() ->
                            new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
            RoleBasedAuthorizer.requireRow(
                    caller, Action.READ_BUILDS, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        }
        Map<UUID, BuildRelease> targets = new HashMap<>();
        for (BuildRelease target : releases.targets(tenant, batch.id())) {
            targets.put(target.id(), target);
        }
        if (targetId != null && !targets.containsKey(targetId)) {
            throw new BuildReleaseNotFoundException(
                    "no target " + targetId + " of release " + releaseId + " in this tenant");
        }
        List<BuildReleaseStep> rows =
                steps.read(tenant, batch.id(), targetId, Math.max(afterSequence, 0), bounded(limit));
        List<BuildReleaseStepEntry> out = new ArrayList<>(rows.size());
        for (BuildReleaseStep row : rows) {
            out.add(new BuildReleaseStepEntry(row, row.targetId() == null ? null : targets.get(row.targetId())));
        }
        return List.copyOf(out);
    }

    /**
     * The window the caller asked for. Zero (or less) means the caller named no size and gets the default;
     * a size past the ceiling is refused, never capped.
     */
    private static int bounded(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        if (limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
        return limit;
    }
}
