package com.lightningpom.core.system;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The installation's setting rows. No tenant column: a setting belongs to the installation, not to a tenant.
 *
 * <p>Which names exist and what makes a value legal is the application's decision, not this port's; the store
 * only reads and writes the rows it is handed.
 */
public interface SystemSettingsStore {

    /** Every stored row, ordered by name. Names with no row are absent, not empty. */
    Map<String, String> readAll();

    Optional<String> read(String key);

    /** Writes one name, inserting the row when it does not exist yet. */
    void write(String key, String value, String actor, Instant now);
}
