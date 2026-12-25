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
 * What one build session's execution came to, once the runner has cloned the branch.
 *
 * <p>Two shapes and never a third: a command exited with a code, or the command was deliberately not run
 * because the branch head is the commit the last successful run already built. {@code commitSha} names the
 * clone in both shapes - it is what the platform stores and what the next automatic start compares against.
 *
 * <p>{@code skipped} is not a success: no process ran, so there is no exit code to report and no artifact to
 * look for. It is also not a failure: nothing went wrong, the machine simply had nothing new to do.
 */
public record BuildOutcome(Integer exitCode, String commitSha, String sourceRevision, boolean skipped) {

    /** The git shape: no source revision, only a commit. */
    public BuildOutcome(Integer exitCode, String commitSha, boolean skipped) {
        this(exitCode, commitSha, null, skipped);
    }

    public BuildOutcome {
        if (skipped) {
            if (exitCode != null) {
                throw new IllegalArgumentException("a skipped build ran no command, so it has no exit code");
            }
            if (commitSha == null && sourceRevision == null) {
                throw new IllegalArgumentException(
                        "a skipped build names the commit or revision it found already built");
            }
        } else if (exitCode == null) {
            throw new IllegalArgumentException("a build that ran reports the command's own exit code");
        }
        if (sourceRevision != null && !sourceRevision.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException(
                    "sourceRevision is a decimal SVN revision, got '" + sourceRevision + "'");
        }
        if (commitSha != null && !commitSha.matches(BuildContract.COMMIT_SHAPE)) {
            throw new IllegalArgumentException(
                    "commitSha is a lower-case SHA-1 or SHA-256 object name, got '" + commitSha + "'");
        }
    }

    /** A command ran; its own code is the answer. */
    public static BuildOutcome exited(int exitCode, String commitSha) {
        return new BuildOutcome(exitCode, commitSha, null, false);
    }

    /** The SVN shape: a command ran and the checkout's revision is the evidence. */
    public static BuildOutcome exited(int exitCode, String commitSha, String sourceRevision) {
        return new BuildOutcome(exitCode, commitSha, sourceRevision, false);
    }

    /** The clone's head is the commit the last successful run built, so nothing was executed. */
    public static BuildOutcome upToDate(String commitSha) {
        return new BuildOutcome(null, commitSha, null, true);
    }

    /** The SVN sibling: the checkout's revision is already built. */
    public static BuildOutcome upToDate(String commitSha, String sourceRevision) {
        return new BuildOutcome(null, commitSha, sourceRevision, true);
    }
}
