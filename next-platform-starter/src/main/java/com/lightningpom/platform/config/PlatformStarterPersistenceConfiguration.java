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
package com.lightningpom.platform.config;

import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.saga.SagaStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.saga.JdbcSagaStore;
import com.lightningpom.platform.infra.jdbc.tx.RetryingUnitOfWork;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class PlatformStarterPersistenceConfiguration {

    /**
     * Runs the migrations through whichever connection this deployment reserved for them.
     *
     * <p>The second connection is how a deployment keeps {@code db/deploy/mysql-privileges.sql}'s promise:
     * that file gives the runtime account row DML and nothing else, so the account Flyway migrates as cannot
     * be the account the application serves requests as. A blank URL keeps the single-connection default,
     * which is what standalone and any one-account deployment use. When the URL is set the credentials are
     * required - see {@link #migrationsThrough} for why the fallback has to be an error rather than the main
     * account.
     */
    @Bean
    FlywayMigrator flywayMigrator(
            DataSource dataSource,
            @Value("${lightningpom.db.migration.url:}") String migrationUrl,
            @Value("${lightningpom.db.migration.username:}") String migrationUsername,
            @Value("${lightningpom.db.migration.password:}") String migrationPassword) {
        return new FlywayMigrator(
                PersistenceSupport.migrationsThrough(dataSource, migrationUrl, migrationUsername, migrationPassword));
    }

    /**
     * {@code migrated} is not read here on purpose: it exists so the container cannot hand a
     * {@code JdbcTemplate} to a store before the schema is in place. Removing the parameter would
     * make table creation a race against first use.
     */
    /** The saga ledger and its coordinator: every service can record a cross-service write locally. */
    @Bean
    SagaStore sagaStore(JdbcTemplate jdbc) {
        return new JdbcSagaStore(jdbc);
    }

    @Bean
    SagaCoordinator sagaCoordinator(SagaStore store, Clock clock) {
        return new SagaCoordinator(store, clock);
    }

    @Bean
    JdbcTemplate jdbcTemplate(DataSource dataSource, FlywayMigrator migrated) {
        return new JdbcTemplate(dataSource);
    }

    /**
     * Detected once from the connection rather than from a property that could disagree with the JDBC
     * URL. Three things in this codebase legitimately vary by database: which migration scripts to run,
     * which upsert/lock spellings the stores use, and how an identifier like {@code last_value} is quoted.
     */
    @Bean
    DatabaseVendor databaseVendor(DataSource dataSource) {
        return DatabaseVendor.of(dataSource);
    }

    /**
     * The recorder is bound to this deployment's {@code spring.application.name}, which is what
     * partitions the audit chain: each service writes its own sequence and its own head row. Every
     * service's {@code application.yml} sets the name, so the same bean declaration serves each one
     * without a per-service copy here. A deployment that forgets the name fails at startup rather than
     * silently collapsing its events into the legacy chain.
     */
    @Bean
    JdbcAuditRecorder auditRecorder(
            JdbcTemplate jdbc, DatabaseVendor vendor, @Value("${spring.application.name}") String service) {
        return new JdbcAuditRecorder(jdbc, vendor, service);
    }

    /**
     * The retry wrapper is not decoration: two operators appending to one tenant's audit chain collide
     * on the sequence number, and the loser used to surface as a failed request after its command had
     * already run on the machine. Measured on MySQL with eight writers on one tenant.
     */
    @Bean
    UnitOfWork unitOfWork(PlatformTransactionManager transactionManager) {
        return new RetryingUnitOfWork(new SpringUnitOfWork(transactionManager));
    }

    /**
     * Instance-local observation counters every service's use cases read. Services that publish them through
     * their own delivery configuration (gateway, audit read side) keep their bean; everywhere else these
     * defaults give the assembly one counter per process instead of a missing-bean failure.
     */
    @Bean
    @ConditionalOnMissingBean
    AuditGapCounter auditGapCounter() {
        return new AuditGapCounter();
    }

    @Bean
    @ConditionalOnMissingBean
    ExpiredInstructionCounter expiredInstructionCounter() {
        return new ExpiredInstructionCounter();
    }
}
