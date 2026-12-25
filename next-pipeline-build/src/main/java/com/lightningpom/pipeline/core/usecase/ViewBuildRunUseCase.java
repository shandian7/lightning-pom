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
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRunSnapshot;
import java.util.UUID;

/**
 * One poll of one run: its row and the chunks after the caller's last sequence.
 *
 * <p>Reading the row and the transcript are two different stores - the row is the tenant's history, the chunks
 * are what this instance still holds - so a control plane that restarts answers the status and an empty
 * transcript rather than a 404. The snapshot says both, and the caller can tell the two apart by the row.
 *
 * <p>The {@code after} cursor is the same shape the exec terminal uses: a dropped connection is recovered by
 * repeating the last request rather than replaying the whole build.
 */
public final class ViewBuildRunUseCase {

    public static final Action ACTION = Action.READ_BUILDS;

    /** One page of a transcript; the wire's own chunk ceiling is far above this. */
    public static final int MAX_CHUNKS = 1_000;

    private final BuildRunStore runs;
    private final BuildConfigStore configs;
    private final BuildGateway gateway;

    public ViewBuildRunUseCase(BuildRunStore runs, BuildGateway gateway) {
        this(runs, null, gateway);
    }

    public ViewBuildRunUseCase(BuildRunStore runs, BuildConfigStore configs, BuildGateway gateway) {
        this.runs = runs;
        this.configs = configs;
        this.gateway = gateway;
    }

    public BuildRunSnapshot view(Principal caller, TenantId tenant, UUID configId, UUID runId, long after, int limit) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        if (after < 0) {
            throw new IllegalArgumentException("after must not be negative, got " + after);
        }
        if (limit < 1 || limit > MAX_CHUNKS) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_CHUNKS + ", got " + limit);
        }
        BuildRun run = BuildRunScope.require(caller, tenant, configId, runId, runs, configs, ACTION);
        return new BuildRunSnapshot(run, gateway.chunks(runId.toString(), after, limit));
    }
}
