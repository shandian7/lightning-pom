package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.tck.PipelineStoreTck;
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
