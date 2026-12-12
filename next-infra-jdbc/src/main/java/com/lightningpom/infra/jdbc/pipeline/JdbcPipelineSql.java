package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

/**
 * The SQL plumbing every pipeline store shares: vendor read hints, placeholder lists and the two scalar
 * encodings rows use. Extracted so the per-cluster stores do not each grow their own copies.
 */
final class JdbcPipelineSql {

    private JdbcPipelineSql() {}

    /** A read that must see committed state under MySQL/PostgreSQL but stays plain on SQLite. */
    static String currentRead(DatabaseVendor vendor, String sql) {
        return vendor == DatabaseVendor.SQLITE ? sql : sql + " FOR UPDATE";
    }

    static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    static Long instant(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }

    static String uuid(UUID value) {
        return value == null ? null : value.toString();
    }
    /** Caps an error string for a row, matching the wording the console shows. */
    static String bounded(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 512 ? value : value.substring(0, 512);
    }
}
