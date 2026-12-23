package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.tck.PipelineStoreTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** The InnoDB adapter through the pipeline aggregate suite. */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPipelineStoreTckTest extends PipelineStoreTck {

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
    protected PipelineStore store() {
        return fixture.pipelines;
    }
}
