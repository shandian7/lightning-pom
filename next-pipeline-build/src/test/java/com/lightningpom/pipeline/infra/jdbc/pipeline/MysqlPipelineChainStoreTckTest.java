package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.tck.PipelineChainStoreTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** The InnoDB adapter through the chain suite, including the skip-locked claim path. */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPipelineChainStoreTckTest extends PipelineChainStoreTck {

    static PipelineTckDatabaseFixture fixture;

    @BeforeAll
    static void connect() {
        fixture = PipelineTckDatabaseFixture.open(
                DatabaseVendor.MYSQL,
                "lightningpom.test.mysql.url",
                "lightningpom.test.mysql.username",
                "lightningpom.test.mysql.password");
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
