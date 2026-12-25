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
import java.util.Map;
import java.util.UUID;

/**
 * The pipeline-build runs, as the MCP tools expose them: reading a run, tailing a stage's log, starting a
 * definition and cancelling a running one.
 */
public interface McpPipelineRunClient {

    /** One pipeline run, with the caller's access to it decided by the owning service. */
    Map<String, Object> viewRun(Principal caller, TenantId tenant, UUID runId);

    /** The tail of one pipeline stage's log. */
    Map<String, Object> tailStageLog(
            Principal caller, TenantId tenant, UUID runId, UUID stageRunId, long afterSeq, int limit);

    /** Starts one pipeline definition. */
    Map<String, Object> startRun(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now);

    /** Cancels one running pipeline. */
    Map<String, Object> cancelRun(Principal caller, TenantId tenant, UUID runId, Instant now);
}
