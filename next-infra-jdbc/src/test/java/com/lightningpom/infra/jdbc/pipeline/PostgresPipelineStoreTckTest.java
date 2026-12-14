package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.tck.PipelineStoreTck;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** The PostgreSQL adapter through the pipeline aggregate suite. */
@EnabledIfSystemProperty(named = "lightningpom.test.postgresql.url", matches = ".+")
class PostgresPipelineStoreTckTest extends PipelineStoreTck {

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
    protected PipelineStore store() {
        return fixture.pipelines;
    }
}
