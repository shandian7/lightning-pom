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
package com.lightningpom.pipeline.internal;

import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pipeline runs the identity service reads.
 *
 * <p>Three fields are what a cross-tenant authorization compares: which run it is, which tenant owns it,
 * and which definition it ran. The run's own graph stays here.
 */
@RestController
@RequestMapping("/internal/pipeline-run-client")
public class PipelineRunClientController {

    private final PipelineRunQueries runs;

    public PipelineRunClientController(PipelineRunQueries runs) {
        this.runs = runs;
    }

    /** One run, or nothing when this tenant has no such id. */
    @PostMapping("/find-run")
    public RunView findRun(@RequestBody RunRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID runId = InternalCaller.id(request.runId(), "runId");
        return runs.findRun(tenantId, runId).map(RunView::of).orElse(null);
    }

    /** The read's request: the tenant and the run it names. */
    public record RunRequest(String tenantId, String runId) {}

    /** One run, as the reading service needs it. */
    public record RunView(UUID id, UUID tenantId, UUID definitionId) {

        static RunView of(PipelineRun run) {
            return new RunView(run.id(), run.tenantId(), run.definitionId());
        }
    }
}
