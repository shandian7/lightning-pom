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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The run rows: the state machine an asynchronous command or script run moves through, and the history an
 * operator reads after the request is gone.
 *
 * <p>The two writes are compare-and-set on "not terminal yet", because the dispatch thread and a shutdown can
 * both try to close one row. The first writer wins; the other reads {@code false} and its reason is not the
 * one the history keeps.
 */
public interface CommandRunStore {

    /** Results are kept for the same window the build domain uses for its run history. */
    int RETENTION_DAYS = 7;

    CommandRun create(CommandRun run);

    Optional<CommandRun> find(TenantId tenant, UUID id);

    /**
     * Several runs in one query, so a batch page assembles its targets' runs without a point query per row.
     * Ids that do not exist (or belong to another tenant) are simply absent from the answer.
     */
    List<CommandRun> findMany(TenantId tenant, Collection<UUID> ids);

    /** Moves a queued row to running; {@code false} when it already left the queue by another path. */
    boolean markRunning(TenantId tenant, UUID id, Instant startedAt);

    /**
     * Ends a non-terminal row. {@code false} when the row was already terminal. The result fields are null
     * for a queued row that never reached a machine; a failed transport carries the reason but no digest.
     */
    boolean finish(
            TenantId tenant,
            UUID id,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant finishedAt);

    /**
     * The same terminal write with the execution proof the machine reported: which rulebook decided, which
     * root and relative directory were used, the names and digest of the environment the child saw, and the
     * refusal code and field for a command that never started. All seven are nullable - a row closed before
     * the machine could report them keeps {@code null}, which reads as "no proof", not as a clean run.
     */
    boolean finish(
            TenantId tenant,
            UUID id,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField,
            Instant finishedAt);

    /** Deletes this tenant's terminal rows that finished before {@code before}; returns how many rows went. */
    int collect(TenantId tenant, Instant before);
}
