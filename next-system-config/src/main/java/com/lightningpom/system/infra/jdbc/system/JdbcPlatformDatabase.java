package com.lightningpom.system.infra.jdbc.system;

import com.lightningpom.system.core.system.PlatformDatabase;
import java.nio.file.Path;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The installation's own database. The snapshot is SQLite's {@code VACUUM INTO}, which writes a consistent
 * copy without stopping the writer; whether this engine can snapshot at all is the caller's decision.
 */
public class JdbcPlatformDatabase implements PlatformDatabase {

    private static final String VACUUM_INTO = "VACUUM INTO '";

    private final JdbcTemplate jdbc;

    public JdbcPlatformDatabase(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String vendorName() {
        return jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName());
    }

    @Override
    public void snapshotTo(Path destination) {
        String quoted = destination.toAbsolutePath().toString().replace("'", "''");
        jdbc.execute(VACUUM_INTO + quoted + "'");
    }
}
