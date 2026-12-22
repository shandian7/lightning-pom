package com.lightningpom.asset.client;

import java.nio.file.Path;
import java.util.UUID;

/**
 * The ground a release's rollback backups are kept on.
 *
 * <p>The contract belongs to the pipeline service, which owns the release and the rollback that reads these
 * backups back. This module keeps its own copy of it because the ground it answers with is this control
 * plane's spool: the pipeline service cannot reach into this module's disk, so the answer has to arrive
 * through a port both sides name the same way.
 *
 * <p>A backup is named by a <em>reference</em> rather than by a path. The reference travels in a row and is
 * read by whichever instance serves the rollback, and an absolute path would name a directory that only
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
