package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.SqliteFixture;
import com.lightningpom.tck.PipelineChainStoreTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** The standalone adapter through the chain conformance suite. */
class JdbcPipelineChainStoreTckTest extends PipelineChainStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;
    static PipelineStore pipelines;
    static PipelineChainStore chains;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("pipeline-chain-tck.db"));
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(fixture.dataSource());
        pipelines = new JdbcPipelineStore(fixture.jdbc(), DatabaseVendor.SQLITE, transactions);
        chains = new JdbcPipelineChainStore(fixture.jdbc(), DatabaseVendor.SQLITE, transactions);
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected PipelineChainStore chains() {
        return chains;
    }

    @Override
    protected PipelineStore pipelines() {
        return pipelines;
    }
}
