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
 * Where one release request stands. Five states, four of them terminal.
 *
 * <p>{@code RUNNING} covers the whole fan-out: every target's pre script, every artifact's pull and push, and
 * every target's post script. {@code SUCCEEDED} means every target reported success; {@code PARTIAL} means at
 * least one did and at least one did not; {@code FAILED} means none did.
 *
 * <p>{@code CANCELLED} is the terminal an operator's cancel asks for when no target succeeded: those already
 * delivered keep their successful target rows, so a cancellation with successes is a {@code PARTIAL}, never a
 * claim that nothing landed. Cancelled targets are not failures - {@code failedCount} names genuine failures
 * only, and the number cancelled is the gap between that count plus successes and {@code targetCount}, which
 * the target rows name one by one.
 *
 * <p>{@code PARTIAL} is a state rather than a count on a failed row because "three of five machines got the
 * artifact" is the fact the operator acts on: the retry is aimed at the other two, not at the whole batch.
 */
public enum BuildReleaseBatchStatus {
    RUNNING,
    SUCCEEDED,
    PARTIAL,
    FAILED,
    CANCELLED;

    /** Whether this is an end state. A terminal batch is evidence, not a cursor. */
    public boolean isTerminal() {
        return this != RUNNING;
    }
}
