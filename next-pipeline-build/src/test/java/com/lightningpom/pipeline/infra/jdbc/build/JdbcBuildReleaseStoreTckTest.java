package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.tck.BuildReleaseStoreTck;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The standalone adapter through the release batch conformance suite. */
class JdbcBuildReleaseStoreTckTest extends BuildReleaseStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("build-release-tck.db"));
    }

    @AfterAll
    static void close() {
        BuildReleaseTckSeed.cleanup(fixture.jdbc());
        fixture.close();
    }

    @Override
    protected Fixture freshFixture() {
        fixture.jdbc().update("DELETE FROM build_release");
        fixture.jdbc().update("DELETE FROM build_release_batch");
        UUID[] ids = BuildReleaseTckSeed.seed(fixture.jdbc(), TENANT, BASE_INSTANT);
        BuildReleaseStore store = new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
        return new Fixture(store, ids[0], ids[1]);
    }
}
