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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.identity.rbac.JdbcPermissionResolver;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CommandBatchServiceTest {

    @TempDir
    Path dir;

    /**
     * The mock start runs the in-transaction hook the real use case runs, so the target is linked to the run
     * exactly as production links it; without this the dispatcher's linkage would never happen under test.
     */
    private static RunScriptUseCase runScriptReturning(CommandRun run) {
        RunScriptUseCase runScript = mock(RunScriptUseCase.class);
        when(runScript.start(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Consumer<CommandRun> hook = invocation.getArgument(7);
                    if (hook != null) {
                        hook.accept(run);
                    }
                    return run;
                });
        return runScript;
    }

    private static CommandRunStore runsReturning(CommandRun run) {
        CommandRunStore runs = mock(CommandRunStore.class);
        when(runs.findMany(any(), any())).thenReturn(List.of(run));
        return runs;
    }

    private static PermissionSnapshot fullSnapshot() {
        return new PermissionSnapshot(
                Set.of(Action.DISPATCH_COMMAND),
                Set.of(),
                Set.of(),
                Map.of(ResourceType.AGENT, ResolvedScope.all(), ResourceType.SCRIPT, ResolvedScope.all()),
                true,
                List.of());
    }

    private static Script script(UUID scriptId, TenantId tenant, UUID actor, Instant at) {
        return new Script(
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
    }

    private static AgentRecord agent(AgentId id, TenantId tenant, Instant at) {
        return new AgentRecord(id, tenant, "a", "key", "1", at, at, null, SubjectKind.AGENT);
    }

    private static final UnitOfWork INLINE_UOW = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void oneScriptFansOutToEveryAuthorizedTargetAndViewsTheirRuns() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("batch.db"));
        new FlywayMigrator(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        CommandBatchStore batches = new JdbcCommandBatchStore(jdbc);
        ScriptStore scripts = mock(ScriptStore.class);
        AgentStore agents = mock(AgentStore.class);
        UUID scriptId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        Instant now = Instant.now();
        when(scripts.find(TenantId.STANDALONE, scriptId))
                .thenReturn(Optional.of(script(scriptId, TenantId.STANDALONE, actor, now)));
        AgentId first = new AgentId(UUID.randomUUID());
        AgentId second = new AgentId(UUID.randomUUID());
        for (AgentId id : List.of(first, second)) {
            when(agents.findById(TenantId.STANDALONE, id)).thenReturn(Optional.of(agent(id, TenantId.STANDALONE, now)));
        }
        CommandRun run = mock(CommandRun.class);
        when(run.id()).thenReturn(UUID.randomUUID());
        when(run.status()).thenReturn(CommandRunStatus.SUCCEEDED);
        RunScriptUseCase runScript = runScriptReturning(run);
        CommandRunStore runs = runsReturning(run);
        PermissionResolver permissions = mock(PermissionResolver.class);
        UserStore users = mock(UserStore.class);
        when(permissions.resolve(TenantId.STANDALONE, actor.toString())).thenReturn(fullSnapshot());
        when(users.rolesOf(actor, TenantId.STANDALONE)).thenReturn(Set.of(Role.OWNER));
        Principal caller = new Principal(actor.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));

        CommandBatchService service = new CommandBatchService(
                batches,
                scripts,
                agents,
                runScript,
                runs,
                new RecordingAudit(),
                INLINE_UOW,
                mock(AbortCommandUseCase.class));
        CommandBatchView batch = service.create(
                caller,
                scriptId,
                List.of(first.value().toString(), second.value().toString()),
                60_000L,
                2,
                Map.of("TARGET", "edge"),
                Map.of(),
                now);

        assertEquals("RUNNING", batch.status());
        assertEquals(1, batch.variableCount());
        assertEquals(0, batch.secretCount());
        assertTrue(batch.targets().stream().allMatch(target -> "QUEUED".equals(target.state())));

        new CommandBatchDispatcher(
                        batches,
                        scripts,
                        runScript,
                        runs,
                        permissions,
                        new StoreUserDirectory(users),
                        Clock.systemUTC())
                .tick(now);

        assertEquals("SUCCEEDED", service.view(caller, batch.id()).status());
        // The values are delivered to the run that expands them; the dispatcher does not invent an empty map.
        verify(runScript, times(2))
                .start(any(), any(), any(), eq(Map.of("TARGET", "edge")), eq(Map.of()), any(), any(), any());
        assertThrows(
                IllegalArgumentException.class, () -> service.create(caller, scriptId, List.of(), null, null, now));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.create(
                        caller,
                        scriptId,
                        List.of(first.value().toString()),
                        60_000L,
                        2,
                        Map.of("bad-name", "x"),
                        Map.of(),
                        now));
    }

    @Test
    void aLeaseHeldByACrashedInstanceIsTakenOverAfterExpiry() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("lease.db"));
        new FlywayMigrator(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        CommandBatchStore batches = new JdbcCommandBatchStore(jdbc);
        ScriptStore scripts = mock(ScriptStore.class);
        AgentStore agents = mock(AgentStore.class);
        UUID scriptId = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        Instant now = Instant.now();
        when(scripts.find(TenantId.STANDALONE, scriptId))
                .thenReturn(Optional.of(script(scriptId, TenantId.STANDALONE, actor, now)));
        AgentId agent = new AgentId(UUID.randomUUID());
        when(agents.findById(TenantId.STANDALONE, agent))
                .thenReturn(Optional.of(agent(agent, TenantId.STANDALONE, now)));
        CommandRun run = mock(CommandRun.class);
        when(run.id()).thenReturn(UUID.randomUUID());
        when(run.status()).thenReturn(CommandRunStatus.SUCCEEDED);
        RunScriptUseCase runScript = runScriptReturning(run);
        CommandRunStore runs = runsReturning(run);
        PermissionResolver permissions = mock(PermissionResolver.class);
        UserStore users = mock(UserStore.class);
        when(permissions.resolve(TenantId.STANDALONE, actor.toString())).thenReturn(fullSnapshot());
        when(users.rolesOf(actor, TenantId.STANDALONE)).thenReturn(Set.of(Role.OWNER));
        Principal caller = new Principal(actor.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
        CommandBatchService service = new CommandBatchService(
                batches,
                scripts,
                agents,
                runScript,
                runs,
                new RecordingAudit(),
                INLINE_UOW,
                mock(AbortCommandUseCase.class));
        CommandBatchView batch =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, now);
        jdbc.update(
                "UPDATE command_batch SET dispatch_owner = 'dead', dispatch_lease_until = ? WHERE id = ?",
                now.plusSeconds(60).toEpochMilli(),
                batch.id().toString());

        CommandBatchDispatcher successor = new CommandBatchDispatcher(
                batches,
                scripts,
                runScript,
                runs,
                permissions,
                new StoreUserDirectory(users),
                "successor",
                Clock.systemUTC());
        successor.tick(now);
        verify(runScript, never()).start(any(), any(), any(), any(), any(), any(), any(), any());
        successor.tick(now.plusSeconds(61));
        verify(runScript, times(1)).start(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void theDispatcherUsesTheRealPermissionSnapshotAndRoleStore() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("real-permissions.db"));
        new FlywayMigrator(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        CommandBatchStore batches = new JdbcCommandBatchStore(jdbc);
        TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
        UUID actor = UUID.randomUUID();
        Instant at = Instant.parse("2026-11-17T00:00:00Z");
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
        ScriptStore scripts = mock(ScriptStore.class);
        AgentStore agents = mock(AgentStore.class);
        UUID scriptId = UUID.randomUUID();
        when(scripts.find(tenant, scriptId)).thenReturn(Optional.of(script(scriptId, tenant, actor, at)));
        AgentId agent = new AgentId(UUID.randomUUID());
        when(agents.findById(tenant, agent)).thenReturn(Optional.of(agent(agent, tenant, at)));
        CommandRun run = mock(CommandRun.class);
        when(run.id()).thenReturn(UUID.randomUUID());
        when(run.status()).thenReturn(CommandRunStatus.SUCCEEDED);
        RunScriptUseCase runScript = runScriptReturning(run);
        CommandRunStore runs = runsReturning(run);
        Principal caller = new Principal(actor.toString(), tenant, Set.of(Role.OWNER));
        CommandBatchService service = new CommandBatchService(
                batches,
                scripts,
                agents,
                runScript,
                runs,
                new RecordingAudit(),
                INLINE_UOW,
                mock(AbortCommandUseCase.class));
        CommandBatchView batch =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, Instant.now());

        new CommandBatchDispatcher(
                        batches,
                        scripts,
                        runScript,
                        runs,
                        permissions,
                        new StoreUserDirectory(users),
                        Clock.systemUTC())
                .tick(Instant.now());

        assertEquals("SUCCEEDED", service.view(caller, batch.id()).status());

        CommandBatchView revoked =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, Instant.now());
        jdbc.update("DELETE FROM app_membership WHERE user_id = ?", actor.toString());
        new CommandBatchDispatcher(
                        batches,
                        scripts,
                        runScript,
                        runs,
                        permissions,
                        new StoreUserDirectory(users),
                        Clock.systemUTC())
                .tick(Instant.now());
        assertEquals("FAILED", service.view(caller, revoked.id()).status());

        jdbc.update(
                "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                        + " VALUES (?, ?, 'OPERATOR', ?)",
                actor.toString(),
                tenant.toString(),
                at.toEpochMilli());
        UUID role = UUID.fromString(jdbc.queryForObject(
                "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'operator'",
                String.class,
                tenant.toString()));
        jdbc.update(
                "DELETE FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ? AND resource_type = 'AGENT'",
                tenant.toString(),
                role.toString());
        jdbc.update(
                "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) VALUES (?, ?, 'AGENT', 'SELF')",
                tenant.toString(),
                role.toString());
        CommandBatchView denied =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, Instant.now());
        new CommandBatchDispatcher(
                        batches,
                        scripts,
                        runScript,
                        runs,
                        permissions,
                        new StoreUserDirectory(users),
                        Clock.systemUTC())
                .tick(Instant.now());
        assertEquals("FAILED", service.view(caller, denied.id()).status());
        verify(runScript, times(1)).start(any(), any(), any(), any(), any(), any(), any(), any());

        jdbc.update(
                "DELETE FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ? AND resource_type = 'AGENT'",
                tenant.toString(),
                role.toString());
        jdbc.update(
                "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) VALUES (?, ?, 'AGENT', 'TENANT')",
                tenant.toString(),
                role.toString());
        CommandBatchView raced =
                service.create(caller, scriptId, List.of(agent.value().toString()), 60_000L, 1, Instant.now());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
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
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdown();
            try {
                pool.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        }
        assertEquals("SUCCEEDED", service.view(caller, raced.id()).status());
        verify(runScript, times(2)).start(any(), any(), any(), any(), any(), any(), any(), any());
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
