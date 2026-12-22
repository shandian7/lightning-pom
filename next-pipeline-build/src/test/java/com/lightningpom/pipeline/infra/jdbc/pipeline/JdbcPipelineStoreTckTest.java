package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.tck.PipelineStoreTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** The standalone adapter through the pipeline aggregate conformance suite. */
class JdbcPipelineStoreTckTest extends PipelineStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;
    static PipelineStore store;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("pipeline-store-tck.db"));
        store = new JdbcPipelineStore(
                fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected PipelineStore store() {
        return store;
    }
}
