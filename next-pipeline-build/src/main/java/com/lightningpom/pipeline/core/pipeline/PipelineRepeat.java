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

/** Bounded FOR_EACH or WHILE repetition for one v2 stage body. */
public record PipelineRepeat(
        Mode mode,
        String items,
        String when,
        String breakWhen,
        int maxIterations,
        int maxParallel,
        String collect,
        PipelineMatrix.FailureMode failureMode,
        Integer maxFailures) {

    public enum Mode {
        FOR_EACH,
        WHILE
    }

    public PipelineRepeat {
        mode = mode == null ? Mode.FOR_EACH : mode;
        maxIterations = maxIterations <= 0 ? 1 : maxIterations;
        maxParallel = maxParallel <= 0 ? 1 : maxParallel;
        failureMode = failureMode == null ? PipelineMatrix.FailureMode.ALL : failureMode;
    }
}
