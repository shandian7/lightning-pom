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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The captured files of a release: what it changed on each machine, and where the old content is kept.
 *
 * <p>The rows are written while the release runs and read when a rollback is asked for. They are the only
 * record of what a release touched on a machine - the release's own rows say how many artifacts landed,
 * not which files existed before.
 *
 * <p>Writing is append-only per file and per target: a release touches each path once, so a second row for
 * the same path would be a different fact rather than a correction. A rollback reads them in the order the
 * release wrote them and undoes them in the reverse order.
 */
public interface BuildReleaseFileStore {

    /**
     * Records one captured file.
     *
     * @throws IllegalStateException when this target already has a row for that path; a release touches each
     *     path once, and a second row would be a second fact about the same file
     */
    void capture(BuildReleaseFile file);

    /** Every captured file of one release, oldest first. */
    List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId);

    /** The captured files of one target of one release, oldest first. */
    List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId);

    /**
     * Every captured file of one tenant, oldest first.
     *
     * <p>The retention sweep reads this: a backup is kept exactly as long as the release that took it is
     * inside its own window, and the window belongs to the release's configuration, so the sweep has to see
     * the releases to ask each one how long its own backups may live.
     */
    List<BuildReleaseFile> forTenant(TenantId tenant);

    /**
     * Moves one captured file's state, which is how a rollback says what it did to it.
     *
     * <p>The write is a compare-and-set on the pending state: a rollback that runs twice must not report
     * the second pass as a second undo of the same file.
     *
     * @return false when the row is missing or has already left the pending state
     */
    boolean markRollback(
            TenantId tenant,
            UUID batchId,
            UUID targetId,
            String relativePath,
            BuildReleaseFileRollbackState state,
            Instant at);

    /**
     * Takes back the rows of one release and the ground they were kept on.
     *
     * <p>The whole release goes at once, because a backup that is half its release is not a state anybody
     * can roll back to: the missing half would look like "this file was never touched".
     */
    int clear(TenantId tenant, UUID batchId, Instant now);
}
