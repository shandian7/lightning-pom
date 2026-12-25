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
package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The build half of the pipeline-build service, as the MCP tools expose it: starting a build run and
 * publishing a succeeded run to an agent path.
 */
public interface McpPipelineBuildClient {

    /** Starts one build configuration. */
    Map<String, Object> startBuildRun(
            Principal caller, TenantId tenant, UUID configId, String requestedRunnerId, Instant now);

    /** Publishes one succeeded build run to the given agent paths. */
    Map<String, Object> startBuildRelease(
            Principal caller, TenantId tenant, UUID configId, UUID runId, List<ReleaseTarget> targets, Instant now);
}
