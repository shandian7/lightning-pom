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
 * A build the runner could not carry to a command exit: the reason is one of the platform codes the
 * {@code BuildEnd} frame speaks ({@code GIT_UNAVAILABLE}, {@code GIT_FAILED}, {@code WORKSPACE_ERROR},
 * {@code CANCELLED}, {@code TIMED_OUT}, {@code ARTIFACT_MISSING}, {@code ARTIFACT_FAILED}), never an engine
 * sentence - the message can name a URL the credential was offered to, and the frame becomes an
 * operator-facing body.
 */
public class BuildFailedException extends RuntimeException {

    private final String reason;

    /** The head the clone landed on, or null when the failure happened before there was one. */
    private final String commitSha;

    /** False when termination could not prove that every observed descendant exited. */
    private final boolean descendantsExited;

    public BuildFailedException(String reason, String message) {
        this(reason, message, null, null);
    }

    public BuildFailedException(String reason, String message, Throwable cause) {
        this(reason, message, cause, null);
    }

    public BuildFailedException(String reason, String message, Throwable cause, String commitSha) {
        this(reason, message, cause, commitSha, true);
    }

    public BuildFailedException(
            String reason, String message, Throwable cause, String commitSha, boolean descendantsExited) {
        super(message, cause);
        this.reason = reason;
        this.commitSha = commitSha;
        this.descendantsExited = descendantsExited;
    }

    /** The platform code the end frame carries; the message itself stays in the runner's log. */
    public String reason() {
        return reason;
    }

    /**
     * The commit the run was working on when it failed, when the clone had already completed. A failure during
     * the clone has no commit: nothing was checked out, so naming one would be a guess.
     */
    public String commitSha() {
        return commitSha;
    }

    public boolean descendantsExited() {
        return descendantsExited;
    }

    /**
     * The same failure, now carrying the commit the build had reached. The daemon knows the head only after the
     * clone and the throw sites are deep inside it, so this attaches the fact on the way out instead of
     * threading a field through every step.
     */
    public BuildFailedException atCommit(String commitSha) {
        return this.commitSha != null || commitSha == null
                ? this
                : new BuildFailedException(reason, getMessage(), this, commitSha, descendantsExited);
    }
}
