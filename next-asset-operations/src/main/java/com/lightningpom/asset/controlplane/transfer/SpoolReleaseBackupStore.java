package com.lightningpom.asset.controlplane.transfer;

import com.lightningpom.asset.client.ReleaseBackupStore;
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
