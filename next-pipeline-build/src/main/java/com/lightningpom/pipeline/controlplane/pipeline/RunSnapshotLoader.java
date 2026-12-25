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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the definition snapshot a run was created with, turning an unreadable row into the run's
 * {@code SNAPSHOT_INVALID} verdict. Extracted from {@code PipelineExecutor} so the tick's snapshot step is one
 * named decision instead of a try/catch in the middle of the state router.
 */
final class RunSnapshotLoader {

    private static final Logger LOG = LoggerFactory.getLogger(RunSnapshotLoader.class);

    private final PipelineRunFinalizer finalizer;

    RunSnapshotLoader(PipelineRunFinalizer finalizer) {
        this.finalizer = finalizer;
    }

    /**
     * @return the parsed snapshot, or {@code null} when the row cannot be read and the run has been failed
     */
    PipelineDefinitionSnapshot load(PipelineRun run) {
        try {
            return PipelinePayloads.definitionSnapshot(run);
        } catch (RuntimeException e) {
            // The row is the record of what the run was; if it cannot be read there is nothing to execute, and
            // the operator needs the parser's reason in the log because the row only keeps the code.
            LOG.warn("pipeline run {} carries an unreadable definition snapshot", run.id(), e);
            finalizer.finish(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return null;
        }
    }
}
