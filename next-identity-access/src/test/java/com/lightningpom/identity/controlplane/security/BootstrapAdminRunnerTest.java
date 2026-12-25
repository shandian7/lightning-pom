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
package com.lightningpom.identity.controlplane.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import com.lightningpom.identity.core.identity.LocalAuthentication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole first-login path in one context: Flyway creates the tables, the runner turns an
 * operator-supplied property into exactly one OWNER, and that OWNER authenticates against the Argon2
 * verifier that was actually stored.
 *
 * <p>Runs in the default profile, so it is excluded from the cluster build: with nacos-config on the
 * classpath, Boot refuses to start without {@code spring.config.import}, and that import lives in
 * application-cluster.yml. The cluster path is covered by ClusterAssemblyTest instead.
 */
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
@Tag("standalone-delivery")
class BootstrapAdminRunnerTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/bootstrap-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String LOGIN = "sre_admin";
    private static final char[] PASSWORD = "first-operator-secret".toCharArray();

    /**
     * A file under {@code target} rather than a {@code @TempDir}: the cached test context outlives the
     * test container, so the SQLite handle is still open when a temporary directory would be deleted.
     */
    @BeforeAll
    static void startFromAnEmptyUserTable() throws Exception {
        Files.deleteIfExists(Path.of("target/bootstrap-test.db"));
    }

    @Autowired
    private LocalAuthentication authentication;

    @Autowired
    private UserStore users;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BootstrapAdminRunner runner;

    @Test
    void theBootstrappedOwnerCanSignInAndTheChainRecordsIt() {
        Principal principal = authentication
                .authenticate(LOGIN, PASSWORD, TenantId.STANDALONE)
                .orElseThrow();

        assertThat(principal.roles()).containsExactly(Role.OWNER);
        assertThat(users.findByLogin(LOGIN).orElseThrow().hasLocalSecret()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class))
                .isEqualTo(1);

        List<AuditChainEntry> chain = audit.chainAfter(TenantId.STANDALONE, 0, 10);
        assertThat(chain).extracting(entry -> entry.event().action()).contains(BootstrapAdminAccount.ACTION);
        assertThat(AuditChain.firstViolation(chain)).isEmpty();
    }

    @Test
    void aRestartWithThePropertyStillSetDoesNotTouchTheAccountItAlreadyMade() {
        String hashBefore = users.findByLogin(LOGIN).orElseThrow().passwordHash();

        runner.afterSingletonsInstantiated();

        assertThat(users.findByLogin(LOGIN).orElseThrow().passwordHash()).isEqualTo(hashBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class))
                .isEqualTo(1);
    }
}
