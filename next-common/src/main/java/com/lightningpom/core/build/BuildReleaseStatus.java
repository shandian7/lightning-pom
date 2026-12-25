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
 * Where one target row of a release stands. Four states, three of them terminal.
 *
 * <p>{@code RUNNING} is written before the target's pre script and covers everything that target does: the
 * script, every artifact's push, and the post script. There is no queue state on purpose - a release is a
 * manual action against a run that already finished, so "asked for" and "started" are the same moment.
 *
 * <p>{@code CANCELLED} is a terminal state the driver writes at a step boundary after an operator asked the
 * batch to stop. It is not a failure: the artifacts that already landed stay on the machine, and the row's
 * delivered counts say how far it got. A target cancelled before its first push has zero delivered bytes.
 *
 * <p>The batch's {@code PARTIAL} belongs to {@link BuildReleaseBatchStatus}; a single target either ends
 * well, fails, or is stopped.
 *
 * <p>A release never outlives its row's terminal: the store's write is a compare-and-set from
 * {@code RUNNING}, so a retried finish cannot overwrite the first answer.
 */
public enum BuildReleaseStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    /** Whether this is an end state. A terminal row is evidence, not a cursor. */
    public boolean isTerminal() {
        return this != RUNNING;
    }
}
