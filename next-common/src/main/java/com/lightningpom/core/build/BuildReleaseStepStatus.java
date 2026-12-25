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
package com.lightningpom.core.build;

/**
 * How one release step ended.
 *
 * <p>Steps are written when they end, never when they start; a step that is still running has no row. That
 * keeps the log a record of facts rather than a half-updated picture, and it is why there is no
 * {@code RUNNING} value: the target row already carries its own start time.
 *
 * <p>{@link #SKIPPED} is not a failure. It says the step was configured away (no pre script, no post
 * script), so a reader does not have to infer "nothing was logged" from an absent row.
 */
public enum BuildReleaseStepStatus {
    SUCCEEDED,
    FAILED,
    SKIPPED
}
