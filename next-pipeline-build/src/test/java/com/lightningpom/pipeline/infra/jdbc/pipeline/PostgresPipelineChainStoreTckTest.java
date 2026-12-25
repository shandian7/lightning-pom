/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.tck.PipelineChainStoreTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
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
