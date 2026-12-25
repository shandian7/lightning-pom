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
package com.lightningpom.asset.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;

/**
 * Assembles one real split service (asset-operations) on the cluster classpath, with Spring Cloud Alibaba
 * present, using the same cluster configuration an operator ships.
 *
 * <p>What this proves: the cluster profile boots a service without Spring Cloud Alibaba breaking
 * auto-configuration ordering, selects the shared JDBC adapters (throttle, transfer ledger, abort inbox,
 * running-command mirror, Flyway-backed stores and JDBC session repository) for this service's own bean
 * graph, and carries the transfer/session settings the code enforces. The split distributes bean ownership
 * across eight services: identity bootstrap, tenant founding and gateway agent-socket routes belong to
 * their own services' assembly tests, not to a resurrected monolithic context here.
 *
 * <p>What this does not prove: anything about MySQL. The database for this run is SQLite on purpose, so that a
 * cluster build carries no external requirement; SQLite is not a fallback for a missing server. The dialect, the
 * row-level behaviour of the cluster deployment and a live Nacos serving {@code lightningpom.yaml} are covered by
 * opt-in runs against a locally started server — the MySQL TCK suites and
 * {@code -Dlightningpom.test.mysql.url} gates for the database, {@code ClusterConfigOnNacosTest} behind
 * {@code LIGHTNINGPOM_NACOS_ADDR} for Nacos — not by Testcontainers, which this project does not use.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@SpringBootTest(classes = AssetOperationsApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClusterAssemblyTest {

    private static final String DATABASE = "target/cluster-assembly-" + UUID.randomUUID() + ".db";

    /**
     * SQLite by default so the cluster build has no external requirement. When
     * {@code lightningpom.test.mysql.url} is set the same context starts against real MySQL, which is the
     * only way to exercise the datasource defaults of application-cluster.yml and the MySQL DDL through
     * the assembled application. The schema it points at has to be empty.
     */
    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        // This scenario is about the cluster's session and assembly wiring, not about audit anchoring; the
        // cluster profile requires a deployment to state its anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");

        String mysql = System.getProperty("lightningpom.test.mysql.url");

        if (mysql == null || mysql.isBlank()) {
            registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
            registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
            return;
        }

        registry.add("spring.datasource.url", () -> mysql);
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private LoginThrottle throttle;

    @Autowired
    private PushFileUseCase pushFile;

    @Autowired
    private PullFileUseCase pullFile;

    @Autowired
    private TransferSpool spool;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private CommandAbortStore aborts;

    @Autowired
    private RunningCommandStore running;

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcIndexedSessionRepository sessionRepository;

    @Autowired
    private TenantStore tenantStore;

    @Autowired
    private UserStore users;

    @Test
    void controlPlaneAssemblesOnTheClusterClasspath() {
        assertNotNull(codes);
        assertNotNull(agents);
        assertNotNull(audit);
        assertNotNull(tenantStore);
        assertNotNull(users);
        assertTrue(port > 0, "the servlet stack should have started");
    }

    @Test
    void migrationsWereAppliedAgainstTheClusterProfile() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Instant now = Instant.now();
        String digest = "ca-" + UUID.randomUUID();

        codes.save(new EnrollmentRecord(digest, tenant, "web-01", "operator", now.plusSeconds(300), null));

        assertEquals(digest, codes.find(digest).orElseThrow().digest());
        assertTrue(agents.list(tenant).isEmpty(), "fresh schema should hold no agents for a new tenant");
    }

    /**
     * Several instances have to agree about who has spent their attempts, so the clustered assembly must
     * hold the shared implementation. Asserting the assembled type is the only way to check a profile
     * choice: no source-level rule can see which adapter a delivery wires.
     */
    @Test
    void theClusterDeliverySharesLoginCounters() {
        assertEquals(JdbcLoginThrottle.class, throttle.getClass());
    }

    /**
     * Several instances have to agree about what is moving, or an operator at the second one sees an empty
     * list while a file is halfway across the network. Visibility is not the same as control: the session
     * still belongs to whichever instance holds the socket, which is exactly why cancel has to check
     * ownership here rather than assume it.
     */
    @Test
    void theClusterDeliverySharesTheTransferLedger() {
        assertEquals(JdbcTransferLedger.class, ledger.getClass());
    }

    /**
     * The row an operator's abort lands on has to be readable by the instance holding the session, which is
     * not necessarily this one. Sharing the table is the whole mechanism.
     */
    @Test
    void theClusterDeliverySharesTheAbortInbox() {
        assertEquals(JdbcCommandAbortStore.class, aborts.getClass());
    }

    @Test
    void theClusterDeliverySharesTheRunningCommandMirror() {
        assertEquals(JdbcRunningCommandStore.class, running.getClass());
    }

    /**
     * The operator's session is the row pair V45 creates in the shared database, not a map in this instance
     * (A-8): a request that lands on another instance finds the signed-in session, which is what lets a load
     * balancer stop pinning a browser to the instance that signed it in. The class assertion is the same shape
     * as the throttle and ledger ones - no source-level rule can see which session store a delivery wires. The
     * two config assertions beside it say the schema is Flyway's rather than Boot's initializer (the initializer
     * would create it as the runtime account, whose DDL grant db/deploy/mysql-privileges.sql withholds) and that
     * the cookie a browser has always presented kept the container's name.
     */
    @Test
    void theClusterDeliverySharesOperatorSessions() {
        assertEquals(JdbcIndexedSessionRepository.class, sessionRepository.getClass());
        assertEquals("never", environment.getProperty("spring.session.jdbc.initialize-schema"));
        assertEquals("JSESSIONID", environment.getProperty("server.servlet.session.cookie.name"));
    }

    /**
     * The cluster profile deliberately repeats no {@code lightningpom.*} key: {@code application.yml} is loaded
     * for both deliveries, so the transfer numbers an operator sets with {@code LIGHTNINGPOM_TRANSFER_*} are the
     * ones a cluster start uses. Worth asserting instead of assuming — a profile that quietly re-declared the
     * ceiling would change what a deployment accepts without touching a line of code.
     *
     * <p>The multipart limit is the sharper half of this test. It is written as a placeholder onto the
     * platform's own ceiling, and if that reference ever broke Spring Boot would fall back to its 1 MB
     * default: every larger upload would be refused by the container before this project's code saw it.
     */
    @Test
    void theClusterProfileCarriesTheTransferCeilingsTheCodeEnforces() {
        assertEquals(131_072L, environment.getProperty("lightningpom.transfer.chunk-bytes", Long.class));
        assertEquals(268_435_456L, environment.getProperty("lightningpom.transfer.max-file-bytes", Long.class));
        assertEquals(
                DataSize.ofBytes(268_435_456L),
                environment.getProperty("spring.servlet.multipart.max-file-size", DataSize.class));
        assertEquals(15_000L, environment.getProperty("lightningpom.agent.heartbeat-interval-millis", Long.class));

        assertNotNull(pushFile);
        assertNotNull(pullFile);
        assertNotNull(spool);
    }
}
