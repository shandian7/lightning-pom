package com.lightningpom.system.infra.jdbc.variable;

import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.system.tck.TenantVariableStoreTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

/** The standalone adapter through the tenant variable conformance suite. */
class JdbcTenantVariableStoreTckTest extends TenantVariableStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("tenant-variable-tck.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected TenantVariableStore freshStore() {
        fixture.jdbc().update("DELETE FROM tenant_variable");
        return new JdbcTenantVariableStore(fixture.jdbc());
    }
}
