package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.tck.PipelineChainStoreTck;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The PostgreSQL adapter through the chain suite.
 *
 * <p>This is the missing third leg of the dialect promise: until it existed, the PostgreSQL branch of
 * {@code lockDownstream} was never asked the same questions as SQLite and InnoDB.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.postgresql.url", matches = ".+")
class PostgresPipelineChainStoreTckTest extends PipelineChainStoreTck {

    static PipelineTckDatabaseFixture fixture;

    @BeforeAll
    static void connect() {
        fixture = PipelineTckDatabaseFixture.open(
                DatabaseVendor.POSTGRESQL,
                "lightningpom.test.postgresql.url",
                "lightningpom.test.postgresql.username",
                "lightningpom.test.postgresql.password");
    }

    @AfterAll
    static void close() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Override
    protected PipelineChainStore chains() {
        return fixture.chains;
    }

    @Override
    protected PipelineStore pipelines() {
        return fixture.pipelines;
    }
}
