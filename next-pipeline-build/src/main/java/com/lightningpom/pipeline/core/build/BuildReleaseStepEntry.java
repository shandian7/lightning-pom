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
package com.lightningpom.pipeline.core.build;

/**
 * One step row with the target it belongs to, for a reader that wants the machine rather than its id.
 *
 * <p>{@code target} is null exactly for the shared pull steps. Attaching the target row here rather than
 * denormalising the machine into every step keeps one copy of "which root/path this target names".
 */
public record BuildReleaseStepEntry(BuildReleaseStep step, BuildRelease target) {

    public BuildReleaseStepEntry {
        if (step == null) {
            throw new IllegalArgumentException("a step entry needs its step");
        }
        if ((step.targetId() == null) != (target == null)) {
            throw new IllegalArgumentException("step " + step.sequence() + " and its target do not agree");
        }
    }
}
