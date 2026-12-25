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
package com.lightningpom.core.port;

import java.nio.file.Path;
import java.util.UUID;

/**
 * The ground a release's rollback backups are kept on.
 *
 * <p>It exists as a port because the ground is a directory on the control plane's disk, and the domain
 * that needs it - "put this old content back" - is the domain that must not know where that disk is. The
 * port also answers the one question the domain really has: <em>is there room</em>.
 *
 * <p>Room is not a nicety. A release that captures a backup it cannot keep would be a release whose
 * rollback silently does nothing, and the platform refuses that instead: it checks before it starts and
 * again as it goes, and it says which release it refused.
 *
 * <p>A backup is named by a <em>reference</em> rather than by a path. The reference travels in a row and
 * is read by whichever instance serves the rollback, and an absolute path would name a directory that only
 * exists on the machine that wrote it.
 */
public interface ReleaseBackupStore {

    /**
     * Where the backup of one file is kept.
     *
     * <p>The ground is isolated per release and per target, so one machine's backups cannot be mistaken for
     * another's and one release's cleanup cannot touch another's.
     */
    Path groundFor(UUID releaseId, UUID targetId, String relativePath);

    /**
     * The reference a row stores for one backup.
     *
     * <p>It names a place rather than a payload, and it is what a later rollback reads back.
     */
    String referenceFor(UUID releaseId, UUID targetId, String relativePath);

    /**
     * The ground one stored reference names.
     *
     * @throws IllegalArgumentException when the reference is not one this store handed out
     */
    Path resolve(String reference);

    /**
     * Whether {@code bytes} more can be kept.
     *
     * <p>The answer is about the whole ground, not about one file: the backups of a release are kept
     * together until the release's retention window ends, so the room a release needs is the sum of what
     * all of its targets will take.
     */
    boolean hasRoomFor(long bytes);

    /**
     * Takes back every backup of one release.
     *
     * <p>The whole release goes at once. A backup that is half its release is not a state anybody can roll
     * back to: the missing half would read as "this file was never touched".
     */
    void discardRelease(UUID releaseId);
}
