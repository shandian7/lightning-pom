package com.lightningpom.platform.infra.jdbc.audit;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.tck.AuditRecorderTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

/** The standalone adapter through the audit chain conformance suite. */
class JdbcAuditRecorderTckTest extends AuditRecorderTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("audit-tck.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected AuditRecorder freshStore() {
        fixture.jdbc().update("DELETE FROM audit_outbox");
        fixture.jdbc().update("DELETE FROM audit_event");
        fixture.jdbc().update("DELETE FROM chain_head");
        return new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
    }
}
