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

/**
 * A release request the platform refuses before any machine is asked.
 *
 * <p>The first two reasons are about the premise rather than the request's shape: the run did not succeed
 * (a release ships artifacts, and nothing else has any), or the run already has a release running (two
 * drivers on one artifact tree would interleave their pushes and their counts). The third says a cancel
 * arrived after the batch reached a terminal - there is nothing left to stop. All answer 409 - the caller
 * can act on each - and each carries its own literal code so the console can branch and the contract
 * generator can see the string.
 */
public class BuildReleaseRefusedException extends RuntimeException {

    public enum Reason {
        /** The run is not in a terminal {@code SUCCEEDED} state, so there are no artifacts to ship. */
        NOT_SUCCEEDED,
        /** Another release of the same run is still running. */
        ALREADY_RUNNING,
        /** The batch is already terminal; a cancel can no longer change what landed. */
        ALREADY_FINISHED,
        /** No release of that id is in this tenant. */
        NO_SUCH_RELEASE,
        /** The release is still running; what it has written so far is not yet a thing to take back. */
        RELEASE_STILL_RUNNING,
        /** The request named a target this release never shipped to. */
        UNKNOWN_TARGETS,
        /** The echo the request carried does not name the targets it asked for. */
        CONFIRM_MISMATCH,
        /** A rollback of this release is already running. */
        ALREADY_ROLLING_BACK,
        /** The backups this rollback needs are gone: they were cleaned up with their release. */
        ROLLBACK_BACKUP_EXPIRED,
        /** Every file of these targets has already been taken back; there is nothing left to undo. */
        NOTHING_TO_ROLL_BACK
    }

    private final Reason reason;

    public BuildReleaseRefusedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
