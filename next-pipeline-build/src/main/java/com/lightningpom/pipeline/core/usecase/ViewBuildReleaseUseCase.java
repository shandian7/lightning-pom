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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseSnapshot;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.UUID;

/**
 * One release, addressed through the run it ships.
 *
 * <p>The answer carries the batch and its target rows. The batch answers the aggregate ("3 of 5 succeeded"),
 * each target answers which machine failed and why. It deliberately carries no transcript - the two transfer
 * ledgers are the operational record, and these rows are the state.
 *
 * <p>The scope is the same as the run's read: another tenant, another configuration or another run
 * answers 404, so the address cannot be used to probe ids across those boundaries.
 */
public final class ViewBuildReleaseUseCase {

    private final BuildReleaseStore releases;
    private final BuildConfigStore configs;

    public ViewBuildReleaseUseCase(BuildReleaseStore releases) {
        this(releases, null);
    }

    public ViewBuildReleaseUseCase(BuildReleaseStore releases, BuildConfigStore configs) {
        this.releases = releases;
        this.configs = configs;
    }

    public BuildReleaseSnapshot view(Principal caller, TenantId tenant, UUID configId, UUID runId, UUID releaseId) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        BuildReleaseBatch batch = releases.findBatch(tenant, releaseId)
                .filter(found ->
                        found.configId().equals(configId) && found.runId().equals(runId))
                .orElseThrow(() -> new BuildReleaseNotFoundException(
                        "no release " + releaseId + " of run " + runId + " in this tenant"));
        requireConfig(caller, tenant, configId);
        return new BuildReleaseSnapshot(batch, releases.targets(tenant, releaseId));
    }

    private void requireConfig(Principal caller, TenantId tenant, UUID configId) {
        if (configs == null) {
            return;
        }
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_BUILDS, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
    }
}
