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
 * Where one build run stands. Six states, four of them terminal.
 *
 * <p>{@code QUEUED} exists for the gap between the row and the machine's answer: the control plane writes the
 * row first, then sends the open frame, and a deployment that dies in that gap leaves a row that says the
 * truth rather than pretending the build ran. {@code RUNNING} is written when the frame was accepted by the
 * session, not when the command started - the runner has no "accepted" frame, and inventing one would add a
 * wire message for a fact the control plane already knows.
 *
 * <p>{@code UP_TO_DATE} is a terminal that ran nothing: the configuration asks to build only changed heads and
 * the runner found the branch already at the commit the last successful run built. It is deliberately not a
 * {@code SUCCEEDED} - that word means a command exited zero - and not a {@code FAILED}, because nothing went
 * wrong. The commit it found is the row's {@code commitSha}, so the history answers "which commit did we skip".
 *
 * <p>A terminal state never moves again. Two ends can race - the operator's cancel and the runner's own
 * {@code BUILD_END} - and the store's update is a compare-and-set on "not terminal yet", so the first answer
 * is the one the row keeps.
 */
public enum BuildRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    UP_TO_DATE;

    /** Whether this is an end state. A terminal row is evidence, not a cursor. */
    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == UP_TO_DATE;
    }
}
