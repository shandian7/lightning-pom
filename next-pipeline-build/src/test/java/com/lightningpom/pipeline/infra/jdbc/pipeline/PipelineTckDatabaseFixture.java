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
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** One opted-in real engine, migrated and wired to both pipeline stores the conformance suites inspect. */
final class PipelineTckDatabaseFixture implements AutoCloseable {

    final HikariDataSource dataSource;
    final PipelineStore pipelines;
    final PipelineChainStore chains;

    private PipelineTckDatabaseFixture(HikariDataSource dataSource, DatabaseVendor vendor) {
        this.dataSource = dataSource;
        new FlywayMigrator(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        this.pipelines = new JdbcPipelineStore(jdbc, vendor, transactions);
        this.chains = new JdbcPipelineChainStore(jdbc, vendor, transactions);
    }

    static PipelineTckDatabaseFixture open(
            DatabaseVendor vendor, String urlProperty, String userProperty, String passwordProperty) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty(urlProperty));
        config.setUsername(System.getProperty(userProperty, "lightningpom"));
        config.setPassword(System.getProperty(passwordProperty, ""));
        config.setMaximumPoolSize(4);
        return new PipelineTckDatabaseFixture(new HikariDataSource(config), vendor);
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
