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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real-MySQL proof for cross-tenant link leases, fencing and immutable artifact references. */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPipelineCrossTenantStoreTest {

    private static HikariDataSource dataSource;
    private static PipelineStore store;
    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager transactions;

    @BeforeAll
    static void connectAndMigrate() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(8);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        transactions = new DataSourceTransactionManager(dataSource);
        store = new JdbcPipelineStore(jdbc, DatabaseVendor.MYSQL, transactions);
    }

    @AfterAll
    static void close() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void concurrentClaimHasOneWinnerAndAnExpiredLeaseCanBeRecovered() throws Exception {
        CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(store);
        JdbcPipelineCrossTenantRunLinkStore links = new JdbcPipelineCrossTenantRunLinkStore(jdbc);
        PipelineCrossTenantRunLink link = links.link(link(seed, PipelineCrossTenantRunLink.Mode.ASYNC));
        Instant now = CrossTenantPipelineTestSeed.AT.plusSeconds(1);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = workers.submit(() -> {
                ready.countDown();
                start.await();
                return links.claim(
                        link.parentTenantId(),
                        link.parentRunId(),
                        link.parentStageRunId(),
                        "first",
                        now.plusSeconds(30),
                        now);
            });
            Future<Boolean> second = workers.submit(() -> {
                ready.countDown();
                start.await();
                return links.claim(
                        link.parentTenantId(),
                        link.parentRunId(),
                        link.parentStageRunId(),
                        "second",
                        now.plusSeconds(30),
                        now);
            });
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            boolean firstWon = first.get(5, TimeUnit.SECONDS);
            boolean secondWon = second.get(5, TimeUnit.SECONDS);
            assertTrue(firstWon ^ secondWon);
            String winner = firstWon ? "first" : "second";
            String loser = firstWon ? "second" : "first";
            assertFalse(links.applied(link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), loser, now));
            assertTrue(links.claim(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "recovered",
                    now.plusSeconds(90),
                    now.plusSeconds(31)));
            assertFalse(links.applied(
                    link.parentTenantId(), link.parentRunId(), link.parentStageRunId(), winner, now.plusSeconds(31)));
            assertTrue(links.applied(
                    link.parentTenantId(),
                    link.parentRunId(),
                    link.parentStageRunId(),
                    "recovered",
                    now.plusSeconds(32)));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void grantLockSerializesRevocationAndSubmissionRecheck() throws Exception {
        JdbcPipelineGrantStore grants = new JdbcPipelineGrantStore(jdbc, DatabaseVendor.MYSQL);
        UUID grantId = UUID.randomUUID();
        UUID upstream = UUID.randomUUID();
        UUID downstream = UUID.randomUUID();
        grants.create(grant(grantId, upstream, downstream, PipelineGrant.Direction.OUTBOUND));
        grants.create(grant(grantId, downstream, upstream, PipelineGrant.Direction.INBOUND));
        UUID lower = upstream.compareTo(downstream) <= 0 ? upstream : downstream;
        UUID higher = lower.equals(upstream) ? downstream : upstream;
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        CountDownLatch revoked = new CountDownLatch(1);
        CountDownLatch snapshotRead = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-grant-lock-", 0).factory());
        try {
            Future<Boolean> revoker = workers.submit(() -> transaction.execute(status -> {
                PipelineGrant first = grants.findForUpdate(lower, grantId).orElseThrow();
                PipelineGrant second = grants.findForUpdate(higher, grantId).orElseThrow();
                grants.update(disabled(first, CrossTenantPipelineTestSeed.AT.plusSeconds(1)));
                grants.update(disabled(second, CrossTenantPipelineTestSeed.AT.plusSeconds(1)));
                revoked.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return true;
            }));
            assertTrue(revoked.await(10, TimeUnit.SECONDS));
            Future<Boolean> submitter = workers.submit(() -> transaction.execute(status -> {
                boolean before = grants.find(lower, grantId).orElseThrow().enabled();
                snapshotRead.countDown();
                PipelineGrant afterLock = grants.findForUpdate(lower, grantId).orElseThrow();
                return before && !afterLock.enabled();
            }));
            assertTrue(snapshotRead.await(10, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(revoker.get(10, TimeUnit.SECONDS));
            assertTrue(submitter.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void dueQueryUsesTheCrossTenantIndexWithoutAFullTableScan() {
        CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(store);
        JdbcPipelineCrossTenantRunLinkStore links = new JdbcPipelineCrossTenantRunLinkStore(jdbc);
        links.link(link(seed, PipelineCrossTenantRunLink.Mode.ASYNC));
        String sql = "SELECT l.id, l.parent_tenant_id, l.parent_run_id, l.parent_stage_run_id,"
                + " l.parent_definition_id, l.child_tenant_id, l.child_run_id, l.child_definition_id,"
                + " l.grant_id, l.instance_key, l.call_depth, l.mode, l.state, l.attempts,"
                + " l.next_attempt_at_epoch_millis, l.claim_token, l.claim_expires_at_epoch_millis,"
                + " l.last_error, l.applied_at_epoch_millis, l.created_at_epoch_millis,"
                + " l.updated_at_epoch_millis"
                + " FROM pipeline_cross_tenant_run_link l"
                + " JOIN pipeline_run c ON c.tenant_id = l.child_tenant_id AND c.id = l.child_run_id"
                + " WHERE l.mode = 'ASYNC'"
                + " AND (l.state = 'PENDING' OR (l.state = 'CLAIMED' AND l.claim_expires_at_epoch_millis <= ?))"
                + " AND l.next_attempt_at_epoch_millis <= ?"
                + " AND c.status IN ('SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL')"
                + " ORDER BY l.next_attempt_at_epoch_millis, l.created_at_epoch_millis, l.id LIMIT ?";
        String plan = jdbc.queryForList(
                        "EXPLAIN ANALYZE " + sql,
                        CrossTenantPipelineTestSeed.AT.toEpochMilli(),
                        CrossTenantPipelineTestSeed.AT.toEpochMilli(),
                        200)
                .toString()
                .toLowerCase();
        assertTrue(plan.contains("idx_pipeline_cross_tenant_due"), plan);
        assertFalse(plan.contains("full table scan on pipeline_cross_tenant_run_link"), plan);
    }

    @Test
    void artifactReferenceIsIdempotentAndKeepsBothTenantForeignKeys() {
        CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(store);
        JdbcPipelineCrossTenantRunLinkStore runLinks = new JdbcPipelineCrossTenantRunLinkStore(jdbc);
        PipelineCrossTenantRunLink runLink = runLinks.link(link(seed, PipelineCrossTenantRunLink.Mode.SYNC));
        JdbcPipelineCrossTenantArtifactLinkStore artifacts = new JdbcPipelineCrossTenantArtifactLinkStore(jdbc);
        PipelineCrossTenantArtifactLink reference = new PipelineCrossTenantArtifactLink(
                UUID.randomUUID(),
                runLink.id(),
                seed.parent().tenantId(),
                seed.parent().run().id(),
                seed.parent().stage().id(),
                seed.child().tenantId(),
                seed.child().run().id(),
                seed.child().stage().id(),
                seed.artifact().id(),
                CrossTenantPipelineTestSeed.AT);

        assertEquals(reference.id(), artifacts.link(reference).id());
        assertEquals(reference.id(), artifacts.link(withId(reference)).id());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM pipeline_cross_tenant_artifact_link WHERE parent_tenant_id = ? AND child_tenant_id = ?",
                        Integer.class,
                        seed.parent().tenantId().toString(),
                        seed.child().tenantId().toString()));
    }

    private static PipelineCrossTenantRunLink link(
            CrossTenantPipelineTestSeed.Seed seed, PipelineCrossTenantRunLink.Mode mode) {
        return new PipelineCrossTenantRunLink(
                UUID.randomUUID(),
                seed.parent().tenantId(),
                seed.parent().run().id(),
                seed.parent().stage().id(),
                seed.parent().definitionId(),
                seed.child().tenantId(),
                seed.child().run().id(),
                seed.child().definitionId(),
                UUID.randomUUID(),
                "",
                1,
                mode,
                PipelineCrossTenantRunLink.State.PENDING,
                0,
                CrossTenantPipelineTestSeed.AT,
                null,
                null,
                null,
                null,
                CrossTenantPipelineTestSeed.AT,
                CrossTenantPipelineTestSeed.AT);
    }

    private static PipelineGrant grant(UUID id, UUID tenant, UUID counterparty, PipelineGrant.Direction direction) {
        return new PipelineGrant(
                id,
                tenant,
                direction,
                counterparty,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Set.of(PipelineGrant.Scope.CALL),
                true,
                null,
                "owner",
                "approver",
                CrossTenantPipelineTestSeed.AT,
                CrossTenantPipelineTestSeed.AT);
    }

    private static PipelineGrant disabled(PipelineGrant grant, Instant now) {
        return new PipelineGrant(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                false,
                grant.expiresAt(),
                grant.createdBy(),
                grant.approvedBy(),
                grant.createdAt(),
                now);
    }

    private static PipelineCrossTenantArtifactLink withId(PipelineCrossTenantArtifactLink link) {
        return new PipelineCrossTenantArtifactLink(
                UUID.randomUUID(),
                link.runLinkId(),
                link.parentTenantId(),
                link.parentRunId(),
                link.parentStageRunId(),
                link.childTenantId(),
                link.childRunId(),
                link.childStageRunId(),
                link.artifactIndexId(),
                link.createdAt());
    }
}
