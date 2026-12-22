package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import org.junit.jupiter.api.Test;

/**
 * The one place a read decides whether it locks rows.
 *
 * <p>The dialect rules worth pinning are three: SQLite takes no lock at all, InnoDB appends {@code FOR UPDATE}
 * to anything, and PostgreSQL refuses that suffix on an aggregate - the form it accepts locks the same rows from
 * inside a subquery. Getting this wrong is silent on SQLite (no enforcement) and fatal on PostgreSQL, which is
 * exactly why the PostgreSQL store contract suite exists.
 */
class JdbcPipelineSqlTest {

    private static final String COUNT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?";
    private static final String ROWS = "SELECT id FROM pipeline_run WHERE tenant_id = ?";

    @Test
    void sqliteTakesNoLockSoItsTestsNeedNoEngine() {
        assertEquals(COUNT, JdbcPipelineSql.currentRead(DatabaseVendor.SQLITE, COUNT));
        assertEquals(ROWS, JdbcPipelineSql.currentRead(DatabaseVendor.SQLITE, ROWS));
    }

    @Test
    void mysqlLocksEveryReadItIsGiven() {
        assertEquals(COUNT + " FOR UPDATE", JdbcPipelineSql.currentRead(DatabaseVendor.MYSQL, COUNT));
        assertEquals(ROWS + " FOR UPDATE", JdbcPipelineSql.currentRead(DatabaseVendor.MYSQL, ROWS));
    }

    @Test
    void postgresqlCountsThroughASubqueryBecauseAnAggregateCannotBeLocked() {
        String count = JdbcPipelineSql.currentRead(DatabaseVendor.POSTGRESQL, COUNT);
        assertFalse(count.endsWith(" FOR UPDATE"), count);
        assertEquals(
                "SELECT COUNT(*) FROM (SELECT 1 FROM pipeline_run WHERE tenant_id = ? FOR UPDATE)"
                        + " lightningpom_locked_rows",
                count);
        assertEquals(ROWS + " FOR UPDATE", JdbcPipelineSql.currentRead(DatabaseVendor.POSTGRESQL, ROWS));
    }
}
