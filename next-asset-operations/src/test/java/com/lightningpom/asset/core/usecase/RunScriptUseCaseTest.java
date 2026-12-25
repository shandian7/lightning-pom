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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptNameTakenException;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptSecretNotInjectableException;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.script.ScriptTemplateException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Running a script, asked about the boundary the design calls most expensive: the plaintext of a secret
 * reaches the machine and nothing else.
 *
 * <p>The dispatch is a recording gateway, so the assertion can look at both sides at once — the argv the
 * machine would receive, and the two chain rows the platform keeps. The store is the same double the library
 * tests use; the row must still be the template after the run.
 */
class RunScriptUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-11T10:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final String SECRET = "s3cr3t!";

    private static final UnitOfWork DIRECT = NoTransactionUnitOfWork.INSTANCE;

    @Test
    void anObserverCannotRunAndDoesNotLearnWhetherTheScriptExists() {
        Fixture fixture = new Fixture();
        Principal observer = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> fixture.runner.run(observer, UUID.randomUUID(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT));
        assertEquals(0, fixture.scripts.lookups, "authorization is checked before the id is used to read anything");
        assertEquals(0, fixture.gateway.calls);
    }

    @Test
    void variablesAndSecretsAreExpandedIntoTheOneCommandTheMachineReceives() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "printf '%s\\n' ${greeting} ${dbPass}");
        Asset asset = fixture.assets.put(AssetAuthType.PASSWORD, "edge-1", AssetCredentials.password(SECRET));

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of("greeting", "hi there"),
                Map.of("dbPass", asset.id().toString()),
                null,
                BASE_INSTANT);

        assertEquals(
                List.of("sh", "-c", "printf '%s\\n' 'hi there' 's3cr3t!'"),
                fixture.gateway.last.argv(),
                "the rendered body is one shell argument, with each value quoted");
        assertEquals(
                "printf '%s\\n' ${greeting} ${dbPass}",
                fixture.scripts.find(TENANT, script.id()).orElseThrow().body(),
                "running does not rewrite the stored template");
    }

    @Test
    void theOptionalEnvironmentIsForwardedToTheDispatchSpec() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("env", "echo $FOO");

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of(),
                Map.of(),
                30_000L,
                Map.of("FOO", "bar"),
                BASE_INSTANT);

        assertEquals(Map.of("FOO", "bar"), fixture.gateway.last.environment());
    }

    @Test
    void trackedStartKeepsBothIdsForwardsEnvironmentAndRunsTheTerminalHook() throws Exception {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("tracked", "echo $FOO");
        TrackingCommandRunStore commands = new TrackingCommandRunStore();
        CountDownLatch terminal = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            RunScriptUseCase tracked = new RunScriptUseCase(
                    fixture.scripts,
                    fixture.runs,
                    fixture.assets,
                    new FixedCipher(),
                    new DispatchCommandUseCase(fixture.agents, fixture.gateway, fixture.audit, DIRECT),
                    fixture.audit,
                    DIRECT,
                    new AuditGapCounter(),
                    commands,
                    worker::submit,
                    tenant -> Map.of());

            RunScriptUseCase.AsyncScriptRun started = tracked.startTracked(
                    fixture.operator(),
                    script.id(),
                    AGENT,
                    Map.of(),
                    Map.of(),
                    30_000L,
                    Map.of("FOO", "bar"),
                    BASE_INSTANT,
                    terminal::countDown);

            assertTrue(terminal.await(5, TimeUnit.SECONDS), "the terminal hook runs after the background dispatch");
            assertEquals(script.id(), started.commandRun().scriptId());
            assertEquals(Map.of("FOO", "bar"), fixture.gateway.last.environment());
            assertEquals(
                    CommandRunStatus.SUCCEEDED,
                    commands.find(TENANT, started.commandRun().id())
                            .orElseThrow()
                            .status());
            assertEquals(started.scriptRunId(), fixture.runs.rows.getFirst().id());
            assertEquals(
                    started.commandRun().commandId(),
                    fixture.runs.rows.getFirst().commandId());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void anArgvScriptIsDispatchedAsAVectorWithoutAShell() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("restart", ScriptKind.ARGV, "systemctl\nrestart\n${service}");

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of("service", "api; rm -rf /"),
                Map.of(),
                null,
                BASE_INSTANT);

        List<String> argv = fixture.gateway.last.argv();
        assertEquals(
                List.of("systemctl", "restart", "api; rm -rf /"),
                argv,
                "an ARGV script is one vector element per line, and a metacharacter in a value is data");
        assertFalse(argv.contains("sh"), "ARGV never goes through a shell");
        assertTrue(
                fixture.audit.byAction(RunScriptUseCase.ACTION).detail().contains("kind=ARGV"),
                "the run row says which reading of the body was used");
    }

    @Test
    void anArgvSecretIsOneArgumentAndIsNotShellQuoted() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("login", ScriptKind.ARGV, "printf\n%s\n${dbPass}");
        Asset asset = fixture.assets.put(AssetAuthType.PASSWORD, "edge-1", AssetCredentials.password(SECRET));

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of(),
                Map.of("dbPass", asset.id().toString()),
                null,
                BASE_INSTANT);

        assertEquals(
                List.of("printf", "%s", SECRET),
                fixture.gateway.last.argv(),
                "the decrypted secret is the whole third argument, not a quoted shell word");
    }

    @Test
    void theChainSeesTheCommandAndTheCountsButNeitherTheValuesNorTheRenderedBody() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "mysql -p${dbPass} -h ${host}");
        Asset asset = fixture.assets.put(AssetAuthType.PASSWORD, "edge-1", AssetCredentials.password(SECRET));

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of("host", "db.internal"),
                Map.of("dbPass", asset.id().toString()),
                30_000L,
                BASE_INSTANT);

        AuditEvent dispatchRow = fixture.audit.byAction(DispatchCommandUseCase.ACTION);
        assertEquals("agent/" + AGENT, dispatchRow.target());
        assertTrue(dispatchRow.detail().contains("argvRedacted=script/" + script.id()), dispatchRow.detail());
        assertFalse(dispatchRow.detail().contains(SECRET), "the dispatch row must not carry the credential");
        assertFalse(dispatchRow.detail().contains("db.internal"), "nor the operator's own values");

        AuditEvent runRow = fixture.audit.byAction(RunScriptUseCase.ACTION);
        assertEquals("script/" + script.id(), runRow.target());
        assertTrue(runRow.detail().contains("variables=1 secrets=1"), runRow.detail());
        assertTrue(runRow.detail().contains("commandId=" + fixture.gateway.last.commandId()), runRow.detail());
        assertTrue(runRow.detail().contains("status=COMPLETED"), runRow.detail());
        assertTrue(
                runRow.detail().contains("runId=" + fixture.runs.rows.getFirst().id()), runRow.detail());
        assertFalse(runRow.detail().contains(SECRET), "the run row must not carry the credential");
        assertFalse(runRow.detail().contains("db.internal"), "values are not recorded, only their count");
    }

    @Test
    void tenantVariablesFillPlaceholdersAndARunParameterWins() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ${region} ${env}");
        fixture.tenantValues.put("region", "eu-west");
        fixture.tenantValues.put("env", "staging");

        fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of("env", "prod"), Map.of(), null, BASE_INSTANT);

        assertEquals(
                List.of("sh", "-c", "echo 'eu-west' 'prod'"),
                fixture.gateway.last.argv(),
                "the tenant value fills what the run did not name, and the run parameter replaces its own name");
    }

    @Test
    void aSecretReferenceWinsOverATenantVariableOfTheSameName() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("login", "printf '%s\\n' ${dbPass}");
        Asset asset = fixture.assets.put(AssetAuthType.PASSWORD, "edge-1", AssetCredentials.password(SECRET));
        fixture.tenantValues.put("dbPass", "from-the-tenant");

        fixture.runner.run(
                fixture.operator(),
                script.id(),
                AGENT,
                Map.of(),
                Map.of("dbPass", asset.id().toString()),
                null,
                BASE_INSTANT);

        assertEquals(
                List.of("sh", "-c", "printf '%s\\n' '" + SECRET + "'"),
                fixture.gateway.last.argv(),
                "a value named for this one run is what the caller meant, so it beats the shared variable");
    }

    /**
     * The gap the chain cannot see: the script really ran on the machine, and the transaction that was to
     * write its run row and its chain event rolled back - taking the sequence number and the head with it,
     * so every integrity query still reports zero gaps. The outcome still reaches the caller (the machine
     * is not going to un-run the script), and the only evidence the loss happened is the instance counter
     * the operations page reads - the same contract {@link DispatchCommandUseCase} keeps for its own row.
     */
    @Test
    void aFailedBookkeepingWriteReturnsTheOutcomeAndTicksTheGapCounter() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("audit-gap", "echo already ran");
        AuditGapCounter gaps = new AuditGapCounter();
        UnitOfWork broken = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
        RunScriptUseCase failing = new RunScriptUseCase(
                fixture.scripts,
                fixture.runs,
                fixture.assets,
                new FixedCipher(),
                new DispatchCommandUseCase(fixture.agents, fixture.gateway, fixture.audit, DIRECT),
                fixture.audit,
                broken,
                gaps);

        ScriptRunOutcome outcome =
                failing.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT);

        assertEquals(0, outcome.result().exitCode(), "the script ran; hiding its outcome does not undo that");
        assertTrue(
                fixture.runs.list(TENANT, script.id(), 10).isEmpty(),
                "the transaction rolled the run row back with the event");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    @Test
    void aPrivateKeyAssetIsRefusedByItsNameBeforeAnythingIsSent() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ${key}");
        Asset key = fixture.assets.put(AssetAuthType.KEY, "jump-host", AssetCredentials.privateKey("PEM", null));

        ScriptSecretNotInjectableException refused = assertThrows(
                ScriptSecretNotInjectableException.class,
                () -> fixture.runner.run(
                        fixture.operator(),
                        script.id(),
                        AGENT,
                        Map.of(),
                        Map.of("key", key.id().toString()),
                        null,
                        BASE_INSTANT));

        assertTrue(refused.getMessage().contains("jump-host"), refused.getMessage());
        assertEquals(0, fixture.gateway.calls, "a refusal before the gateway costs no handshake");
        assertNullNoEvents(fixture);
    }

    @Test
    void anAssetFromAnotherTenantLooksAbsent() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ${dbPass}");
        TenantId other = new TenantId(UUID.randomUUID());
        Asset foreign = fixture.assets.put(other, AssetAuthType.PASSWORD, "edge-1", AssetCredentials.password(SECRET));

        assertThrows(
                AssetNotFoundException.class,
                () -> fixture.runner.run(
                        fixture.operator(),
                        script.id(),
                        AGENT,
                        Map.of(),
                        Map.of("dbPass", foreign.id().toString()),
                        null,
                        BASE_INSTANT));
        assertEquals(0, fixture.gateway.calls);
        assertNullNoEvents(fixture);
    }

    @Test
    void aReferenceThatIsNotAnAssetIdIsRefusedBeforeAnythingIsSent() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ${dbPass}");

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.runner.run(
                        fixture.operator(),
                        script.id(),
                        AGENT,
                        Map.of(),
                        Map.of("dbPass", "not-a-uuid"),
                        null,
                        BASE_INSTANT));
        assertTrue(refused.getMessage().contains("dbPass"), refused.getMessage());
        assertEquals(0, fixture.gateway.calls);
        assertNullNoEvents(fixture);
    }

    @Test
    void aMissingPlaceholderIsRefusedBeforeDispatch() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ${dbPass}");

        ScriptTemplateException refused = assertThrows(
                ScriptTemplateException.class,
                () -> fixture.runner.run(
                        fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT));

        assertTrue(refused.getMessage().contains("${dbPass}"), refused.getMessage());
        assertEquals(0, fixture.gateway.calls);
        assertNullNoEvents(fixture);
    }

    @Test
    void anUnknownScriptIsNotFound() {
        Fixture fixture = new Fixture();

        assertThrows(
                ScriptNotFoundException.class,
                () -> fixture.runner.run(
                        fixture.operator(), UUID.randomUUID(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT));
        assertEquals(0, fixture.gateway.calls);
    }

    @Test
    void theDefaultTimeoutAppliesWhenTheRequestOmitsOne() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ok");

        fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT);

        assertEquals(RunScriptUseCase.DEFAULT_TIMEOUT_MILLIS, fixture.gateway.last.timeoutMillis());
    }

    @Test
    void aTimeoutOutsideTheCeilingIsRefused() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ok");

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), 0L, BASE_INSTANT));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.runner.run(
                        fixture.operator(),
                        script.id(),
                        AGENT,
                        Map.of(),
                        Map.of(),
                        RunScriptUseCase.MAX_TIMEOUT_MILLIS + 1,
                        BASE_INSTANT));
        assertEquals(0, fixture.gateway.calls);
    }

    @Test
    void aDispatchThatNeverReachedAMachineWritesNoRunRow() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ok");
        fixture.agents.revoke();

        assertThrows(
                AgentUnreachableException.class,
                () -> fixture.runner.run(
                        fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT));

        assertFalse(
                fixture.audit.events.stream().anyMatch(event -> event.action().equals(RunScriptUseCase.ACTION)),
                "a script that never ran must not claim it did");
        assertTrue(fixture.runs.rows.isEmpty(), "a dispatch that reached no machine has no history row");
    }

    @Test
    void aZeroExitIsCompletedAndANonZeroExitIsFailed() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ok");

        fixture.gateway.willExit(0);
        fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT);
        fixture.gateway.willExit(7);
        fixture.runner.run(
                fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT.plusSeconds(1));

        assertEquals(
                List.of(ScriptRunStatus.FAILED, ScriptRunStatus.COMPLETED),
                fixture.runs.rows.stream().map(ScriptRun::status).toList(),
                "newest first: the second run exited 7, the first exited 0");
        assertEquals(7, fixture.runs.rows.getFirst().exitCode());
        assertEquals(0, fixture.runs.rows.getLast().exitCode());
    }

    @Test
    void aNullExitIsAbortedAndATimedOutResultIsTimedOut() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "sleep 30");

        fixture.gateway.willExit(null);
        fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT);
        fixture.gateway.willTimeOut();
        fixture.runner.run(
                fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT.plusSeconds(1));

        assertEquals(
                List.of(ScriptRunStatus.TIMED_OUT, ScriptRunStatus.ABORTED),
                fixture.runs.rows.stream().map(ScriptRun::status).toList());
        assertTrue(
                fixture.runs.rows.stream().allMatch(run -> run.exitCode() == null),
                "neither a stop nor a deadline produces an exit code");
    }

    @Test
    void theHistoryRowNamesTheSameCommandTheMachineReceived() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "echo ok");

        ScriptRunOutcome outcome =
                fixture.runner.run(fixture.operator(), script.id(), AGENT, Map.of(), Map.of(), null, BASE_INSTANT);

        assertEquals(fixture.gateway.last.commandId(), outcome.run().commandId());
        assertEquals(fixture.gateway.last.commandId(), outcome.result().commandId());
        assertEquals(1, fixture.runs.rows.size());
        assertEquals(script.id(), fixture.runs.rows.getFirst().scriptId());
        assertEquals(AGENT, fixture.runs.rows.getFirst().agentId());
        assertEquals("operator-1", fixture.runs.rows.getFirst().actor());
        assertEquals(BASE_INSTANT, fixture.runs.rows.getFirst().startedAt());
    }

    private static void assertNullNoEvents(Fixture fixture) {
        assertTrue(fixture.audit.events.isEmpty(), "a refused run writes no chain row: " + fixture.audit.events);
    }

    /** Everything one case needs, wired the way the control plane wires it. */
    private static final class Fixture {

        final FakeScriptStore scripts = new FakeScriptStore();
        final FakeRunStore runs = new FakeRunStore();
        final FakeAssetStore assets = new FakeAssetStore();
        final RecordingGateway gateway = new RecordingGateway();
        final RecordingAudit audit = new RecordingAudit();
        final FixedAgentStore agents = new FixedAgentStore();
        final Map<String, String> tenantValues = new LinkedHashMap<>();
        final RunScriptUseCase runner = new RunScriptUseCase(
                scripts,
                runs,
                assets,
                new FixedCipher(),
                new DispatchCommandUseCase(agents, gateway, audit, DIRECT),
                audit,
                DIRECT,
                new AuditGapCounter(),
                null,
                null,
                tenant -> Map.copyOf(tenantValues));

        Principal operator() {
            return new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
        }
    }

    private static final class FixedAgentStore extends StubAgentStore {
        private AgentRecord agent =
                new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", BASE_INSTANT, BASE_INSTANT, null);

        void revoke() {
            agent = agent.revokedAt(BASE_INSTANT.plusSeconds(1));
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return tenant.equals(TENANT) && id.equals(AGENT) ? Optional.of(agent) : Optional.empty();
        }

        @Override
        public void save(AgentRecord ignored) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RecordingGateway implements CommandGateway {

        private CommandExecutionSpec last;
        private int calls;
        private Integer exitCode = 0;
        private boolean timedOut;

        void willExit(Integer code) {
            exitCode = code;
            timedOut = false;
        }

        void willTimeOut() {
            exitCode = null;
            timedOut = true;
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            calls++;
            last = spec;
            return new CommandResult(
                    spec.commandId(),
                    exitCode,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    timedOut,
                    false);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    private static final class FixedCipher implements AssetSecretCipher {

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return AssetCredentials.password(SECRET);
        }
    }

    /** Tenant-aware, map-shaped asset store: the tenant is part of every lookup, as the port requires. */
    private static final class FakeAssetStore implements AssetStore {

        private final Map<UUID, Asset> rows = new LinkedHashMap<>();

        Asset put(AssetAuthType authType, String name, AssetCredentials credentials) {
            return put(TENANT, authType, name, credentials);
        }

        Asset put(TenantId tenant, AssetAuthType authType, String name, AssetCredentials credentials) {
            Asset asset = new Asset(
                    UUID.randomUUID(),
                    tenant,
                    name,
                    "10.0.0.1",
                    22,
                    "ops",
                    authType,
                    new SealedSecret("sealed-" + name, 1),
                    null,
                    "",
                    BASE_INSTANT,
                    "operator",
                    BASE_INSTANT,
                    "operator");
            rows.put(asset.id(), asset);
            return asset;
        }

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(list(tenant), asset -> scope.allows(asset.id(), null, callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Asset> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(asset -> asset.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(asset -> asset.tenant().equals(tenant));
        }

        @Override
        public void create(Asset asset) {
            rows.put(asset.id(), asset);
        }

        @Override
        public boolean update(Asset asset, Instant expectedUpdatedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeScriptStore implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();
        private int lookups;

        Script put(String name, String body) {
            return put(name, ScriptKind.SHELL, body);
        }

        Script put(String name, ScriptKind kind, String body) {
            Script script = new Script(
                    UUID.randomUUID(),
                    TENANT,
                    name,
                    "",
                    body,
                    "",
                    BASE_INSTANT,
                    "operator",
                    BASE_INSTANT,
                    "operator",
                    kind);
            rows.put(script.id(), script);
            return script;
        }

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(
                    list(tenant), script -> scope.allows(script.id(), script.createdBy(), callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Script> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(script -> script.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            lookups++;
            return Optional.ofNullable(rows.get(id))
                    .filter(script -> script.tenant().equals(tenant));
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return rows.values().stream()
                    .filter(script ->
                            script.tenant().equals(tenant) && script.name().equals(name))
                    .findFirst();
        }

        @Override
        public void create(Script script) {
            if (findByName(script.tenant(), script.name()).isPresent()) {
                throw new ScriptNameTakenException("a script named " + script.name() + " already exists");
            }
            rows.put(script.id(), script);
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class TrackingCommandRunStore implements CommandRunStore {

        private final Map<UUID, CommandRun> rows = new ConcurrentHashMap<>();

        @Override
        public CommandRun create(CommandRun run) {
            rows.put(run.id(), run);
            return run;
        }

        @Override
        public Optional<CommandRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(run -> run.tenant().equals(tenant));
        }

        @Override
        public List<CommandRun> findMany(TenantId tenant, Collection<UUID> ids) {
            return ids.stream()
                    .map(id -> find(tenant, id))
                    .flatMap(Optional::stream)
                    .toList();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            AtomicBoolean changed = new AtomicBoolean();
            rows.computeIfPresent(id, (ignored, current) -> {
                if (!current.tenant().equals(tenant) || current.status() != CommandRunStatus.QUEUED) {
                    return current;
                }
                changed.set(true);
                return new CommandRun(
                        current.id(),
                        current.tenant(),
                        current.agent(),
                        current.actor(),
                        current.commandId(),
                        current.scriptId(),
                        CommandRunStatus.RUNNING,
                        null,
                        null,
                        null,
                        0,
                        null,
                        0,
                        false,
                        false,
                        current.createdAt(),
                        startedAt,
                        null);
            });
            return changed.get();
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID id,
                CommandRunStatus status,
                String failureReason,
                Integer exitCode,
                String stdoutSha256,
                int stdoutBytes,
                String stderrSha256,
                int stderrBytes,
                boolean truncated,
                boolean outputIncomplete,
                Instant finishedAt) {
            AtomicBoolean changed = new AtomicBoolean();
            rows.computeIfPresent(id, (ignored, current) -> {
                if (!current.tenant().equals(tenant) || current.status().isTerminal()) {
                    return current;
                }
                changed.set(true);
                return new CommandRun(
                        current.id(),
                        current.tenant(),
                        current.agent(),
                        current.actor(),
                        current.commandId(),
                        current.scriptId(),
                        status,
                        failureReason,
                        exitCode,
                        stdoutSha256,
                        stdoutBytes,
                        stderrSha256,
                        stderrBytes,
                        truncated,
                        outputIncomplete,
                        current.createdAt(),
                        current.startedAt(),
                        finishedAt);
            });
            return changed.get();
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID id,
                CommandRunStatus status,
                String failureReason,
                Integer exitCode,
                String stdoutSha256,
                int stdoutBytes,
                String stderrSha256,
                int stderrBytes,
                boolean truncated,
                boolean outputIncomplete,
                String policyId,
                String cwdRootId,
                String cwdRelative,
                List<String> envNames,
                String envSha256,
                String refusalCode,
                String refusalField,
                Instant finishedAt) {
            return finish(
                    tenant,
                    id,
                    status,
                    failureReason,
                    exitCode,
                    stdoutSha256,
                    stdoutBytes,
                    stderrSha256,
                    stderrBytes,
                    truncated,
                    outputIncomplete,
                    finishedAt);
        }

        @Override
        public int collect(TenantId tenant, Instant before) {
            return (int) rows.values().stream()
                    .filter(run -> run.tenant().equals(tenant)
                            && run.status().isTerminal()
                            && run.finishedAt() != null
                            && run.finishedAt().isBefore(before))
                    .map(CommandRun::id)
                    .filter(id -> rows.remove(id) != null)
                    .count();
        }
    }

    /** Newest first, the same order the port's real adapter returns. */
    private static final class FakeRunStore implements ScriptRunStore {

        private final List<ScriptRun> rows = new ArrayList<>();

        @Override
        public void record(ScriptRun run) {
            rows.add(0, run);
        }

        @Override
        public List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit) {
            return rows.stream()
                    .filter(run -> run.tenant().equals(tenant) && run.scriptId().equals(scriptId))
                    .limit(limit)
                    .toList();
        }
    }
}
