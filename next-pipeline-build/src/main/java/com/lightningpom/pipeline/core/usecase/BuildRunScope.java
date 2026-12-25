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
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.UUID;

/**
 * The one answer to "may this caller read or move this run": the run must belong to the named configuration,
 * and when the configuration store is wired the row scope gates it. Two use cases ask it - the read and the
 * cancel - and a second copy of the block would let one of them drift while the other stays right.
 */
final class BuildRunScope {

    private BuildRunScope() {}

    static BuildRun require(
            Principal caller,
            TenantId tenant,
            UUID configId,
            UUID runId,
            BuildRunStore runs,
            BuildConfigStore configs,
            Action action) {
        BuildRun run = runs.find(tenant, runId)
                .filter(candidate -> candidate.configId().equals(configId))
                .orElseThrow(() -> new BuildRunNotFoundException("no run " + runId + " of configuration " + configId));
        if (configs != null) {
            BuildConfig config = configs.find(tenant, configId)
                    .orElseThrow(() ->
                            new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
            RoleBasedAuthorizer.requireRow(
                    caller, action, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        }
        return run;
    }
}
