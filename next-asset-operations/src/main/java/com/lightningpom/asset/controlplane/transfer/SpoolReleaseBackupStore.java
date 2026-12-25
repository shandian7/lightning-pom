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
package com.lightningpom.asset.controlplane.transfer;

import com.lightningpom.core.port.ReleaseBackupStore;
import java.nio.file.Path;
import java.util.UUID;

/**
 * The rollback backups on the control plane's own ground.
 *
 * <p>It is the spool that holds them, because the spool is already the answer to "where does this control
 * plane keep the bytes it is holding" and a second ground would be a second answer to the same question.
 */
public class SpoolReleaseBackupStore implements ReleaseBackupStore {

    private final TransferSpool spool;

    public SpoolReleaseBackupStore(TransferSpool spool) {
        this.spool = spool;
    }

    @Override
    public Path groundFor(UUID releaseId, UUID targetId, String relativePath) {
        return spool.allocateBackup(releaseId, targetId, relativePath);
    }

    @Override
    public String referenceFor(UUID releaseId, UUID targetId, String relativePath) {
        return spool.backupReference(releaseId, targetId, relativePath);
    }

    @Override
    public Path resolve(String reference) {
        return spool.resolveBackup(reference);
    }

    @Override
    public boolean hasRoomFor(long bytes) {
        return spool.hasRoomFor(bytes);
    }

    @Override
    public void discardRelease(UUID releaseId) {
        spool.discardBackups(releaseId);
    }
}
