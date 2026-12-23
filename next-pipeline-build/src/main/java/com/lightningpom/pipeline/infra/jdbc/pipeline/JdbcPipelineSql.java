package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

/**
 * The SQL plumbing every pipeline store shares: vendor read hints, placeholder lists and the two scalar
 * encodings rows use. Extracted so the per-cluster stores do not each grow their own copies.
 */
final class JdbcPipelineSql {

    private JdbcPipelineSql() {}

    /**
     * A read that must see committed state under MySQL/PostgreSQL but stays plain on SQLite.
     *
     * <p>PostgreSQL refuses {@code FOR UPDATE} on an aggregate - {@code SELECT COUNT(*) ... FOR UPDATE} fails with
     * {@code 0A000 "FOR UPDATE is not allowed with aggregate functions"} - so the locking form wraps the
     * counting query in a subquery and counts its rows. The same rows are locked either way, which is what the
     * active-slot check needs; InnoDB accepts both spellings and keeps the shorter one.
     */
    static String currentRead(DatabaseVendor vendor, String sql) {
        if (vendor == DatabaseVendor.SQLITE) {
            return sql;
        }
        if (vendor == DatabaseVendor.POSTGRESQL && sql.startsWith("SELECT COUNT(")) {
            // The inner statement selects rows - no aggregate - so it may carry the lock; the outer
            // query does the counting.
            String fromClause = sql.substring("SELECT COUNT(*) ".length());
            return "SELECT COUNT(*) FROM (SELECT 1 " + fromClause + " FOR UPDATE) lightningpom_locked_rows";
        }
        return sql + " FOR UPDATE";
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
