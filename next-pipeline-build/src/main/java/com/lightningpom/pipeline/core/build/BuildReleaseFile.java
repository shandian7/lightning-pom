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
import java.util.Objects;
import java.util.UUID;

/**
 * One file one release changed on one machine: what it did there, and what the old content was.
 *
 * <p>This row is the whole reason a rollback is possible. It is written before the release overwrites the
 * file, and it carries the old bytes' digest and the spool ground they were kept on, so a later rollback
 * can put them back without having read the machine again.
 *
 * <p>The row is written per file, not per target, because a release moves several files to a target and
 * each of them may have been in a different state before it. A {@link BuildReleaseFileAction#CREATED} row
 * carries no digest and no spool path: there was no old content, and the rollback knows to delete rather
 * than to restore.
 *
 * <p>{@code relativePath} is the path under the target's root, exactly as the release named it. It is
 * stored because a rollback has to find the file again on the same machine, and it is validated at the edge
 * for the same reason the release's own path was: a row that names {@code ../} would make a rollback reach
 * outside the root the operator exposed.
 */
public record BuildReleaseFile(
        UUID id,
        TenantId tenant,
        UUID batchId,
        UUID targetId,
        String relativePath,
        BuildReleaseFileAction action,
        String oldSha256,
        long oldSizeBytes,
        String backupPath,
        BuildReleaseFileRollbackState rollbackState,
        Instant capturedAt,
        Instant rolledBackAt) {

    /** The digest column's width; a SHA-256 in hex is 64 characters. */
    public static final int MAX_SHA256_CHARS = 64;

    /** The same ceiling the release's own path column takes. */
    public static final int MAX_RELATIVE_PATH_CHARS = 512;

    /** The spool reference column's width; it names a place, not a payload. */
    public static final int MAX_BACKUP_PATH_CHARS = 512;

    public BuildReleaseFile {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(rollbackState, "rollbackState");
        Objects.requireNonNull(capturedAt, "capturedAt");
        relativePath = requireRelativePath(relativePath);
        if (action == BuildReleaseFileAction.REPLACED) {
            if (oldSha256 == null || oldSha256.isBlank() || oldSha256.length() > MAX_SHA256_CHARS) {
                throw new IllegalArgumentException("a replaced file carries the digest of the old content");
            }
            if (oldSizeBytes <= 0) {
                // The transfer protocol refuses a zero-byte file ("an empty file is not a transfer"), so a
                // zero-byte old file could be captured as a row and never pushed back. Refusing it here
                // makes the release fail at capture instead of promising an undo that cannot run.
                throw new IllegalArgumentException("a replaced file carries the size of the old content");
            }
            if (backupPath == null || backupPath.isBlank() || backupPath.length() > MAX_BACKUP_PATH_CHARS) {
                throw new IllegalArgumentException("a replaced file names the ground its old content is kept on");
            }
        } else {
            if (oldSha256 != null || oldSizeBytes != 0 || backupPath != null) {
                throw new IllegalArgumentException(
                        "a created file has no old content, so it carries no digest, no size and no ground");
            }
        }
        if (rollbackState == BuildReleaseFileRollbackState.PENDING) {
            if (rolledBackAt != null) {
                throw new IllegalArgumentException("a file nobody has rolled back carries no rolling-back time");
            }
        } else {
            if (rolledBackAt == null) {
                throw new IllegalArgumentException("a rolled-back file carries the time it was rolled back");
            }
            if (rolledBackAt.isBefore(capturedAt)) {
                throw new IllegalArgumentException("a file cannot be rolled back before it was captured");
            }
        }
    }

    /** Whether this row can put something back; a created file can only be removed. */
    public boolean restorable() {
        return action == BuildReleaseFileAction.REPLACED;
    }

    /**
     * A relative path under the target's root.
     *
     * <p>The rules are the agent's own: no absolute path, no {@code ..}, no empty segment. A row that named
     * anything else would let a rollback reach a file the operator never exposed - the same reason the
     * release's own path is checked before it is stored.
     */
    private static String requireRelativePath(String value) {
        String trimmed = requirePresentPath(value);
        String text = trimmed.replace('\\', '/');
        rejectAbsolutePath(text, value);
        rejectBadSegments(text, value);
        return text;
    }

    private static String requirePresentPath(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a captured file names its path");
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_RELATIVE_PATH_CHARS) {
            throw new IllegalArgumentException(
                    "a captured path is at most " + MAX_RELATIVE_PATH_CHARS + " characters, got " + trimmed.length());
        }
        return trimmed;
    }

    private static void rejectAbsolutePath(String text, String value) {
        if (text.startsWith("/") || text.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("a captured path is relative to a root, got '" + value + "'");
        }
    }

    private static void rejectBadSegments(String text, String value) {
        for (String segment : text.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                throw new IllegalArgumentException(
                        "a captured path has no empty segments or '.' entries, got '" + value + "'");
            }
            if ("..".equals(segment)) {
                throw new IllegalArgumentException(
                        "a captured path may not climb out of its root, got '" + value + "'");
            }
        }
    }
}
