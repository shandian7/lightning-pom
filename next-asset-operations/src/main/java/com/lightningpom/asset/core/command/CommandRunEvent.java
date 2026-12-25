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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.command.CommandRunStatus;
import java.time.Instant;

/**
 * One state transition a caller may not have seen yet. The sequence is stable for the life of the row:
 * {@link #QUEUED_SEQUENCE} is the queued row, {@link #DISPATCH_SEQUENCE} the dispatch, {@link #TERMINAL_SEQUENCE}
 * the terminal answer. A poll sends the last sequence it holds as {@code after}, so a dropped connection
 * resumes instead of replaying. The three numbers are defined here once so the producer and the run row's
 * {@code terminalSequence()} cannot drift apart.
 */
public record CommandRunEvent(
        long sequence,
        CommandRunStatus status,
        Instant at,
        Integer exitCode,
        String failureReason,
        String stdoutSha256,
        int stdoutBytes,
        String stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean outputIncomplete) {

    public static final long QUEUED_SEQUENCE = 1L;
    public static final long DISPATCH_SEQUENCE = 2L;
    public static final long TERMINAL_SEQUENCE = 3L;
}
