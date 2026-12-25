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
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import java.util.UUID;

/**
 * One configuration's recent runs, newest first - the console's history drawer.
 *
 * <p>The answer is the run rows without their transcripts: a history page lists twenty builds and the log
 * belongs to the one the operator opens. The configuration is read first so an id that names nothing answers
 * the same 404 as its other routes, instead of an empty list that would read as "this configuration never ran".
 */
public final class ListBuildRunsUseCase {

    public static final int DEFAULT_LIMIT = 50;

    /** The most rows one history read returns; the console asks for this and scrolls. */
    public static final int MAX_LIMIT = 200;

    private final BuildConfigStore configs;
    private final BuildRunStore runs;

    public ListBuildRunsUseCase(BuildConfigStore configs, BuildRunStore runs) {
        this.configs = configs;
        this.runs = runs;
    }

    public List<BuildRun> list(Principal caller, TenantId tenant, UUID configId, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        var config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_BUILDS, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
        return runs.recent(tenant, configId, limit);
    }

    /** One page of the same history; the configuration's row scope gates the whole page. */
    public PageResult<BuildRun> page(Principal caller, TenantId tenant, UUID configId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        var config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_BUILDS, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        return runs.pageRecent(tenant, configId, request);
    }
}
