package com.lightningpom.system.core.system;

import java.nio.file.Path;

/**
 * The installation's own database, as the platform sees it: which engine answered, and a consistent snapshot
 * of the whole of it.
 *
 * <p>The engine's product name is read from the connection rather than from a property someone has to keep in
 * step with the URL. Whether a snapshot is possible at all is the application's decision — this port only
 * says what the engine is and performs the snapshot it is asked for.
 */
public interface PlatformDatabase {

    /** The engine's own product name, or null when the connection did not report one. */
    String vendorName();

    /** Writes a consistent snapshot of the whole database to this path. */
    void snapshotTo(Path destination);
}
