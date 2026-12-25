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
package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Ends one build session with its outcome. Exactly one of these arrives per {@link BuildOpen}, whatever
 * ended the build: the command exited, the deadline killed it, the control plane cancelled it, or the
 * runner could not start it at all.
 *
 * <p>{@code exitCode} is the command's own code, or null when no command exited - a clone that failed, a
 * cancel before the process started, a deadline. A non-zero exit code with {@code failed} null is a normal
 * build failure the operator reads from the code; {@code failed} is reserved for the platform's own reasons
 * the code cannot express:
 *
 * <ul>
 *   <li>{@code BUSY} - another build holds this runner's single slot;
 *   <li>{@code CANCELLED} - the control plane sent {@link BuildCancel};
 *   <li>{@code TIMED_OUT} - the deadline killed the build;
 *   <li>{@code GIT_UNAVAILABLE} - the runner machine has no system git;
 *   <li>{@code GIT_FAILED} - the clone itself failed (bad ref, refused credential, unreachable host);
 *   <li>{@code WORKSPACE_ERROR} - the workspace could not be prepared;
 *   <li>{@code DOCKER_UNAVAILABLE} - a container build was asked of a machine whose engine does not answer;
 *   <li>{@code DOCKERFILE_MISSING} - a container build named a Dockerfile the clone does not contain;
 *   <li>{@code DOCKER_FAILED} - the engine refused or failed the build itself;
 *   <li>{@code PUSH_FAILED} - the image was built and tagged but the registry refused the push;
 *   <li>{@code ARTIFACT_MISSING} - a configured artifact path is not in the cloned workspace;
 *   <li>{@code ARTIFACT_FAILED} - the artifact could not be collected (a link, a traversal, a missing tar);
 *   <li>{@code RUNNER_ERROR} - the runner failed inside its own code; the log names the exception class.
 * </ul>
 *
 * <p>{@code commitSha} is the HEAD the clone landed on, once there is one: the history records which commit a
 * run built (or refused to rebuild). It is null when no clone completed - a busy slot, a cancel before the
 * clone, a refused credential - because a commit that was never checked out is not evidence.
 *
 * <p>{@code skipped} says the command was deliberately not run: the configuration asked to build only changed
 * heads, and the clone's HEAD is the commit the last successful run already built. It is neither a success nor
 * a failure, so the frame carries no exit code and no reason beside it; the run's terminal is its own state
 * ({@code UP_TO_DATE}), not {@code FAILED} with a sentence.
 *
 * <p>{@code logTruncated} says the output crossed the runner's log budget: the chunks the platform accepted
 * are all the evidence there is, and the end of the transcript is not the end of what the command printed.
 */
public record BuildEnd(
        String requestId,
        Integer exitCode,
        String failed,
        boolean logTruncated,
        String commitSha,
        String sourceRevision,
        boolean skipped) {

    /** The git shape: no source revision, only a commit. */
    public BuildEnd(
            String requestId,
            Integer exitCode,
            String failed,
            boolean logTruncated,
            String commitSha,
            boolean skipped) {
        this(requestId, exitCode, failed, logTruncated, commitSha, null, skipped);
    }

    /** The pre-skip shape every older caller used: an outcome with no commit and nothing skipped. */
    public BuildEnd(String requestId, Integer exitCode, String failed, boolean logTruncated) {
        this(requestId, exitCode, failed, logTruncated, null, null, false);
    }

    public BuildEnd {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        if (failed != null) {
            if (failed.isBlank()) {
                throw new IllegalArgumentException("failed must be a reason code or null");
            }
            WireText.requireWellFormed(failed, "failed");
            if (exitCode != null) {
                throw new IllegalArgumentException(
                        "a platform failure carries no exit code: the command's own exit is a different fact");
            }
            if (skipped) {
                throw new IllegalArgumentException(
                        "a skipped build is not a failure: it reports the commit, not a reason");
            }
        }
        if (commitSha != null && !BuildOpen.isCommit(commitSha)) {
            throw new IllegalArgumentException(
                    "commitSha is a lower-case SHA-1 or SHA-256 object name, got '" + commitSha + "'");
        }
        if (sourceRevision != null && !sourceRevision.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException(
                    "sourceRevision is a decimal SVN revision, got '" + sourceRevision + "'");
        }
        if (skipped) {
            if (exitCode != null) {
                throw new IllegalArgumentException("a skipped build ran no command, so it has no exit code");
            }
            if (commitSha == null && sourceRevision == null) {
                throw new IllegalArgumentException(
                        "a skipped build names the commit or revision it found already built; without it the answer"
                                + " is unreadable");
            }
        }
    }
}
