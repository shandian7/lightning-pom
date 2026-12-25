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
package com.lightningpom.asset.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.asset.client.StoreUserDirectory;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandBatchView;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.asset.infra.jdbc.command.JdbcCommandBatchStore;
import com.lightningpom.audit.core.usecase.RecordingAudit;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.identity.rbac.JdbcPermissionResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlCommandBatchDispatcherTest {

    @Test
    void twoInstancesClaimAndDispatchOnceAgainstRealMysql() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                System.getProperty("lightningpom.test.mysql.url"),
                System.getProperty("lightningpom.test.mysql.username", "root"),
                System.getProperty("lightningpom.test.mysql.password", ""));
        new FlywayMigrator(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
        UUID actor = UUID.randomUUID();
        Instant at = Instant.now();
        jdbc.update(
                "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                tenant.toString(),
                "tenant",
                at.toEpochMilli());
        jdbc.update(
                "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                        + " VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                actor.toString(),
                "admin",
                "admin",
                at.toEpochMilli());
        jdbc.update(
                "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                        + " VALUES (?, ?, 'OPERATOR', ?)",
                actor.toString(),
                tenant.toString(),
                at.toEpochMilli());
        new RbacBootstrap(new JdbcRbacBootstrapStore(jdbc, new DataSourceTransactionManager(dataSource))).run(at);

        PermissionResolver permissions = new JdbcPermissionResolver(jdbc);
        UserStore users = new JdbcUserStore(jdbc);
        CommandBatchStore batches = new JdbcCommandBatchStore(jdbc);
        ScriptStore scripts = mock(ScriptStore.class);
        AgentStore agents = mock(AgentStore.class);
        RunScriptUseCase runScript = mock(RunScriptUseCase.class);
        CommandRunStore runs = mock(CommandRunStore.class);
        UUID scriptId = UUID.randomUUID();
        Script script = new Script(
                scriptId,
                tenant,
                "deploy",
                "",
                "echo hi",
                "",
                at,
                actor.toString(),
                at,
                actor.toString(),
                ScriptKind.SHELL);
        when(scripts.find(tenant, scriptId)).thenReturn(Optional.of(script));
        AgentId agent = new AgentId(UUID.randomUUID());
        when(agents.findById(tenant, agent))
                .thenReturn(
                        Optional.of(new AgentRecord(agent, tenant, "a", "key", "1", at, at, null, SubjectKind.AGENT)));
        CommandRun run = mock(CommandRun.class);
        when(run.id()).thenReturn(UUID.randomUUID());
        when(run.status()).thenReturn(CommandRunStatus.SUCCEEDED);
        when(runScript.start(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Consumer<CommandRun> hook = invocation.getArgument(7);
                    if (hook != null) {
                        hook.accept(run);
                    }
                    return run;
                });
        when(runs.findMany(any(), any())).thenReturn(List.of(run));
        Principal caller = new Principal(actor.toString(), tenant, Set.of(Role.OWNER));
        CommandBatchService service = new CommandBatchService(
                batches,
                scripts,
                agents,
                runScript,
                runs,
                new RecordingAudit(),
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        return work.get();
                    }
                },
                mock(AbortCommandUseCase.class));
        CommandBatchView batch =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, at);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Instant sameInstant = Instant.now();
        for (String owner : List.of("a", "b")) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                    return;
                }
                new CommandBatchDispatcher(
                                batches,
                                scripts,
                                runScript,
                                runs,
                                permissions,
                                new StoreUserDirectory(users),
                                owner,
                                Clock.systemUTC())
                        .tick(sameInstant);
            });
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals("SUCCEEDED", service.view(caller, batch.id()).status());
        verify(runScript, times(1)).start(any(), any(), any(), any(), any(), any(), any(), any());
    }

    private static final class RecordingAudit implements AuditRecorder {
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
