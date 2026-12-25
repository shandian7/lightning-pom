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
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One structured line of a release's story: which target, which step, how it ended, and when.
 *
 * <p>The log is bounded by construction rather than by a cleanup job: one batch has at most
 * {@link #MAX_STEPS_PER_BATCH} rows, the arithmetic being every target's pre/post/finish plus one push per
 * artifact, plus the shared manifest and artifact pulls. The console reads it with an {@code after} cursor,
 * so reconnecting never replays the lines it already holds.
 *
 * <p>{@code detail} carries facts, not output: a script step names its exit code and output digests/byte
 * counts (the command channel already reports only those), and a transfer step names the artifact and its
 * size. Bounded text is what keeps the row inside its column and the log inside the console.
 *
 * <p>{@code targetId} is null exactly for {@link BuildReleaseStepKind#PULL}, the one step that is shared by
 * every target of the batch.
 */
public record BuildReleaseStep(
        long sequence,
        TenantId tenant,
        UUID batchId,
        UUID targetId,
        BuildReleaseStepKind kind,
        BuildReleaseStepStatus status,
        String detail,
        Instant occurredAt) {

    /** The column's width; the writer clips what it learned into this before the row is built. */
    public static final int MAX_DETAIL_CHARS = 256;

    /**
     * The most rows one release can produce, forwards and backwards.
     *
     * <p>Forwards: every target keeps one step per artifact (the capture and the push), plus its pre
     * script, its post script and its finish; the batch adds one manifest pull and one pull per artifact.
     * Backwards: a rollback writes one step per file it undoes - a push for the ones it puts back and a
     * delete for the ones it removes - plus a finish per target.
     *
     * <p>The runner enforces the ceiling as a last line of defence, and this number is the arithmetic it
     * checks.
     */
    public static final int MAX_STEPS_PER_BATCH =
            BuildReleaseBatch.MAX_TARGETS * (BuildArtifacts.MAX_ARTIFACTS * 3 + 4) + BuildArtifacts.MAX_ARTIFACTS + 1;

    public BuildReleaseStep {
        if (sequence < 1) {
            throw new IllegalArgumentException("a release step carries the sequence it was written under");
        }
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (kind == BuildReleaseStepKind.PULL && targetId != null) {
            throw new IllegalArgumentException("a pull is shared by the batch, so it names no target");
        }
        if (kind != BuildReleaseStepKind.PULL && targetId == null) {
            throw new IllegalArgumentException("a " + kind + " step belongs to one target");
        }
        if (detail != null && detail.length() > MAX_DETAIL_CHARS) {
            throw new IllegalArgumentException(
                    "a release step detail is at most " + MAX_DETAIL_CHARS + " characters, got " + detail.length());
        }
    }
}
