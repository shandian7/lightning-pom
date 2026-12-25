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
package com.lightningpom.core.command;

/**
 * Where one asynchronous command or script run stands.
 *
 * <p>Six states, four of them terminal. {@code QUEUED} is the row the control plane writes before the machine
 * is asked; {@code RUNNING} is written when the dispatch leaves this instance. {@code TIMED_OUT} is a terminal
 * state rather than an HTTP 504 because the request no longer holds the wait: the machine may still be running,
 * but the platform's answer is "no result inside the deadline". {@code ABORTED} is the operator's stop, and
 * {@code FAILED} carries a reason when the command exited non-zero, the outcome was lost, or the machine could
 * not be reached.
 */
public enum CommandRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    ABORTED,
    TIMED_OUT;

    /** Whether this is an end state. A terminal row is evidence, not a cursor. */
    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == ABORTED || this == TIMED_OUT;
    }
}
