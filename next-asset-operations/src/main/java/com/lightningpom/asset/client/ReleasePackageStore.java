package com.lightningpom.asset.client;

import java.nio.file.Path;

/**
 * The two byte-moving steps of an install: fetch the package, unpack it into place.
 *
 * <p>The contract belongs to the system-config service, which owns the release channel and the upgrade
 * centre. This module reads an agent upgrade package through it, so it keeps its own copy of the port
 * rather than importing the one service.
 *
 * <p>The bounds (a 1 GiB ceiling, no entry escaping its directory) are enforced by the implementation, so
 * every caller gets the same guarantees.
 */
public interface ReleasePackageStore {

    void download(String url, Path target);

    /**
     * Downloads when the channel serves the file, answering {@code false} when it does not (404/410). Used for
     * the optional {@code <package>.sha256}: a channel that never published one is not an error, because the
     * Ed25519 signature is the mandatory check.
     */
    boolean downloadIfPresent(String url, Path target);

    void unpack(Path archive, Path target);
}
