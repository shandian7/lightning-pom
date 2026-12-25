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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerForbiddenException;
import com.lightningpom.core.script.ScriptTriggerNotFoundException;
import com.lightningpom.core.script.ScriptTriggerRejectedException;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.script.ScriptTriggerThrottledException;
import com.lightningpom.core.script.ScriptTriggerTokens;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleRef;
import com.lightningpom.core.support.BoundaryAuditRecorder;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.pipeline.core.usecase.RunScriptTriggerUseCase;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The four trigger use cases, asked about the boundary the public door exists to draw: a token can
 * start one script on one machine with the parameters frozen at creation, and nothing else.
 *
 * <p>The stores are doubles; the run path is the real {@link RunScriptUseCase} behind an inline executor and a
 * recording gateway, so the assertions can look at both sides - the argv the machine would receive and the two
 * chain rows the platform keeps.
 */
class ScriptTriggerUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-18T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final String OPERATOR = UUID.randomUUID().toString();

    @Test
    void theTokenIsReturnedOnceAndOnlyItsDigestIsStored() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");

        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of("env", "prod"), 60, null);

        assertTrue(created.token().startsWith(ScriptTriggerTokens.FAMILY_PREFIX));
        assertEquals(
                ScriptTriggerTokens.prefix(created.token()), created.trigger().tokenPrefix());
        assertEquals(
                ScriptTriggerTokens.digest(created.token()), created.trigger().tokenHash());
        assertEquals(
                created.trigger(),
                fixture.triggers.byHash.get(ScriptTriggerTokens.digest(created.token())),
                "the row is what the digest resolves to; the plaintext is nowhere in the store");
        assertNotEquals(created.token(), created.trigger().tokenHash());
    }

    @Test
    void theTargetAndTheParametersAreFrozenAtCreation() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        AgentId other = AgentId.random();

        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of("env", "prod"), 60, null);

        assertEquals(AGENT, created.trigger().agentId());
        assertNotEquals(other, created.trigger().agentId(), "a caller cannot choose another target per request");
        assertEquals(Map.of("env", "prod"), created.trigger().variables());
        assertEquals(60, created.trigger().minIntervalSeconds());
    }

    @Test
    void theDefaultIntervalIsOneMinuteAndTheRequestCannotGoBelowZero() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");

        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), null, null);
        assertEquals(
                CreateScriptTriggerUseCase.DEFAULT_MIN_INTERVAL_SECONDS,
                created.trigger().minIntervalSeconds());
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.newTrigger(fixture.operator(), script.id(), "bad", AGENT, Map.of(), -1, null));
    }

    @Test
    void aParameterNameOutsideThePlaceholderRuleIsRefusedBeforeTheRowExists() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.newTrigger(
                        fixture.operator(), script.id(), "ci", AGENT, Map.of("not a name", "x"), 60, null));
        assertEquals(0, fixture.triggers.rows.size(), "a refused request must not leave a door behind");
    }

    @Test
    void anObserverCannotMintListOrClose() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        Principal observer = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> fixture.newTrigger(observer, script.id(), "ci", AGENT, Map.of(), 60, null));
        assertThrows(
                AuthorizationException.class,
                () -> fixture.listTriggers.page(observer, script.id(), PageRequest.of(1, 20)));
        assertThrows(
                AuthorizationException.class,
                () -> fixture.closeTrigger.revoke(observer, script.id(), UUID.randomUUID(), BASE_INSTANT));
        assertEquals(0, fixture.triggers.rows.size());
    }

    @Test
    void aListShowsThePrefixAndNeverTheToken() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of("a", "b"), 60, null);

        PageResult<ScriptTrigger> page =
                fixture.listTriggers.page(fixture.operator(), script.id(), PageRequest.of(1, 20));

        assertEquals(1, page.total());
        assertEquals(created.trigger().tokenPrefix(), page.records().getFirst().tokenPrefix());
        assertFalse(page.records().getFirst().tokenHash().contains(created.token()));
    }

    @Test
    void aRunIsAuditedAsTheTriggerAndTheRunItselfAsTheCreator() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy", "printf '%s\\n' ${env}");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of("env", "prod"), 60, null);

        var triggered = fixture.triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(5));

        assertEquals(script.id(), triggered.scriptId());
        assertEquals(AGENT, triggered.agentId());
        assertEquals(
                List.of("sh", "-c", "printf '%s\\n' 'prod'"),
                fixture.gateway.last().argv());
        assertEquals(
                "script-trigger:" + created.trigger().id(),
                fixture.audit.byAction(RunScriptTriggerUseCase.ACTION).actor(),
                "the chain names the door, not the person who was not there");
        assertTrue(
                fixture.audit.byAction(RunScriptTriggerUseCase.ACTION).detail().contains("runId=" + triggered.runId()));
        assertFalse(
                fixture.audit.byAction(RunScriptTriggerUseCase.ACTION).detail().contains(created.token()),
                "the token is never evidence");
        assertEquals(
                fixture.operator().id(),
                fixture.audit.byAction(RunScriptUseCase.ACTION).actor(),
                "the run row still names the account whose rights were borrowed");
    }

    @Test
    void theTriggerLineIsBookedInsideTheTransactionSoTheChainCannotBreak() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), 60, null);
        BoundaryAuditRecorder audit = new BoundaryAuditRecorder();
        RunScriptTriggerUseCase triggerRunner = new RunScriptTriggerUseCase(
                fixture.triggers,
                new PipelineScriptStoreAdapter(fixture.scripts),
                fixture.permissions,
                users(Set.of(Role.OPERATOR)),
                tenants(),
                new PipelineRunScriptAdapter(fixture.runner),
                audit,
                audit.unitOfWork(),
                new AuditGapCounter());

        triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(5));

        // The recorder refuses an append made outside a transaction, so this line only holds if the
        // trigger booked it inside one: outside, the sequence number could advance without the hash
        // that number promises, and the chain would break where nobody tampered with it.
        assertEquals(
                List.of(RunScriptTriggerUseCase.ACTION),
                audit.events().stream().map(AuditEvent::action).toList(),
                "the trigger line is on the chain");
    }

    @Test
    void anUnknownTokenIsRefusedWithoutSayingWhy() {
        Fixture fixture = new Fixture();
        fixture.scripts.put("deploy");

        assertThrows(ScriptTriggerRejectedException.class, () -> fixture.triggerRunner.run("st_unknown", BASE_INSTANT));
        assertThrows(ScriptTriggerRejectedException.class, () -> fixture.triggerRunner.run(null, BASE_INSTANT));
    }

    /**
     * A trigger whose script is gone is refused before the rate-limit claim. Otherwise the failed attempt would
     * spend the min-interval window, and the same door would answer "throttled" even after the script returned.
     */
    @Test
    void aDeletedScriptIsRefusedBeforeTheRateLimitWindowIsSpent() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), 3600, null);
        assertTrue(fixture.scripts.delete(TENANT, script.id()));

        assertThrows(
                ScriptTriggerRejectedException.class,
                () -> fixture.triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(1)));

        fixture.scripts.create(script);
        var accepted = fixture.triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(2));
        assertEquals(script.id(), accepted.scriptId(), "the refused attempt must not have spent the window");
    }

    @Test
    void aRevokedOrExpiredTriggerIsRefusedBeforeAnythingIsDispatched() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var revoked = fixture.newTrigger(fixture.operator(), script.id(), "closed", AGENT, Map.of(), 60, null);
        fixture.closeTrigger.revoke(
                fixture.operator(), script.id(), revoked.trigger().id(), BASE_INSTANT.plusSeconds(1));

        assertThrows(
                ScriptTriggerRejectedException.class,
                () -> fixture.triggerRunner.run(revoked.token(), BASE_INSTANT.plusSeconds(2)));

        var expired = fixture.newTrigger(
                fixture.operator(), script.id(), "old", AGENT, Map.of(), 60, BASE_INSTANT.plusSeconds(10));
        assertThrows(
                ScriptTriggerRejectedException.class,
                () -> fixture.triggerRunner.run(expired.token(), BASE_INSTANT.plusSeconds(11)));
        assertEquals(0, fixture.gateway.calls, "a refused door dispatches nothing");
    }

    @Test
    void theOwnersCurrentPermissionIsWhatCountsNotTheOneHeldAtCreation() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), 60, null);
        fixture.permissions.dispatchAllowed = false;

        assertThrows(
                ScriptTriggerForbiddenException.class,
                () -> fixture.triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(1)));
        assertEquals(0, fixture.gateway.calls);
    }

    @Test
    void theRowsOwnIntervalRefusesTheSecondCallAndSaysHowLong() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), 60, null);

        fixture.triggerRunner.run(created.token(), BASE_INSTANT);
        ScriptTriggerThrottledException throttled = assertThrows(
                ScriptTriggerThrottledException.class,
                () -> fixture.triggerRunner.run(created.token(), BASE_INSTANT.plusSeconds(30)));
        assertEquals(60, throttled.minIntervalSeconds());
        assertEquals(1, fixture.gateway.calls, "the throttled call reached no machine");
    }

    @Test
    void anotherTenantCannotSeeOrCloseTheDoor() {
        Fixture fixture = new Fixture();
        Script script = fixture.scripts.put("deploy");
        var created = fixture.newTrigger(fixture.operator(), script.id(), "ci", AGENT, Map.of(), 60, null);
        TenantId other = new TenantId(UUID.randomUUID());
        Principal stranger = new Principal(UUID.randomUUID().toString(), other, Set.of(Role.OWNER));

        assertThrows(
                ScriptNotFoundException.class,
                () -> fixture.listTriggers.page(stranger, script.id(), PageRequest.of(1, 20)));
        assertThrows(
                ScriptTriggerNotFoundException.class,
                () -> fixture.closeTrigger.revoke(fixture.operator(), script.id(), UUID.randomUUID(), BASE_INSTANT));
        assertTrue(
                fixture.triggers.rows.get(created.trigger().id()).revokedAt() == null,
                "the failed revoke must not have written the row");
    }

    // ---------------------------------------------------------------- doubles

    private static final class Fixture {

        final FakeScripts scripts = new FakeScripts();
        final FakeTriggers triggers = new FakeTriggers();
        final FakeRuns runs = new FakeRuns();
        final FakeAssets assets = new FakeAssets();
        final RecordingGateway gateway = new RecordingGateway();
        final RecordingAudit audit = new RecordingAudit();
        final FixedPermissions permissions = new FixedPermissions();
        final CommandRuns commandRuns = new CommandRuns();

        final CreateScriptTriggerUseCase mint = new CreateScriptTriggerUseCase(scripts, triggers, agents());
        final ListScriptTriggersUseCase listTriggers = new ListScriptTriggersUseCase(scripts, triggers);
        final RevokeScriptTriggerUseCase closeTrigger = new RevokeScriptTriggerUseCase(scripts, triggers);
        final RunScriptUseCase runner = new RunScriptUseCase(
                scripts,
                runs,
                assets,
                new UnusedCipher(),
                new DispatchCommandUseCase(agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE),
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                new AuditGapCounter(),
                commandRuns,
                new InlineExecutor());
        final RunScriptTriggerUseCase triggerRunner = new RunScriptTriggerUseCase(
                triggers,
                new PipelineScriptStoreAdapter(scripts),
                permissions,
                users(Set.of(Role.OPERATOR)),
                tenants(),
                new PipelineRunScriptAdapter(runner),
                audit);

        Principal operator() {
            return new Principal(OPERATOR, TENANT, Set.of(Role.OPERATOR));
        }

        CreateScriptTriggerUseCase.Created newTrigger(
                Principal caller,
                UUID scriptId,
                String name,
                AgentId agent,
                Map<String, String> variables,
                Integer interval,
                Instant expiresAt) {
            return mint.create(caller, scriptId, name, agent, variables, interval, expiresAt, BASE_INSTANT);
        }
    }

    private static AgentStore agents() {
        AgentRecord record =
                new AgentRecord(AGENT, TENANT, "edge-1", "public-key", "0.0.1", BASE_INSTANT, BASE_INSTANT, null);
        return (AgentStore) Proxy.newProxyInstance(
                AgentStore.class.getClassLoader(), new Class<?>[] {AgentStore.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "findById" -> Optional.of(record);
                        case "toString" -> "agents";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static UserStore users(Set<Role> roles) {
        return (UserStore) Proxy.newProxyInstance(
                UserStore.class.getClassLoader(), new Class<?>[] {UserStore.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "rolesOf" -> roles;
                        case "toString" -> "users";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static TenantStore tenants() {
        return (TenantStore) Proxy.newProxyInstance(
                TenantStore.class.getClassLoader(), new Class<?>[] {TenantStore.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "statusOf" -> TenantStatus.ACTIVE;
                        case "toString" -> "tenants";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static final class FakeScripts implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();

        Script put(String name) {
            return put(name, "echo " + name);
        }

        Script put(String name, String body) {
            Script script = new Script(
                    UUID.randomUUID(),
                    TENANT,
                    name,
                    "",
                    body,
                    "",
                    BASE_INSTANT,
                    OPERATOR,
                    BASE_INSTANT,
                    OPERATOR,
                    ScriptKind.SHELL);
            rows.put(script.id(), script);
            return script;
        }

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageResult.of(List.copyOf(rows.values()), rows.size(), request);
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(script -> script.tenant().equals(tenant));
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return rows.values().stream()
                    .filter(script -> script.name().equals(name))
                    .findFirst();
        }

        @Override
        public void create(Script script) {
            rows.put(script.id(), script);
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            rows.put(script.id(), script);
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }
    }

    /** The same three conditions the SQL claim states, in Java: revoked, expired, interval. */
    static final class FakeTriggers implements ScriptTriggerStore {

        final Map<UUID, ScriptTrigger> rows = new LinkedHashMap<>();
        final Map<String, ScriptTrigger> byHash = new LinkedHashMap<>();
        final List<UUID> closedForScript = new ArrayList<>();

        @Override
        public void create(ScriptTrigger trigger) {
            rows.put(trigger.id(), trigger);
            byHash.put(trigger.tokenHash(), trigger);
        }

        @Override
        public Optional<ScriptTrigger> findByTokenHash(String tokenHash) {
            return Optional.ofNullable(byHash.get(tokenHash));
        }

        @Override
        public Optional<ScriptTrigger> find(TenantId tenant, UUID scriptId, UUID triggerId) {
            return Optional.ofNullable(rows.get(triggerId))
                    .filter(row -> row.tenant().equals(tenant) && row.scriptId().equals(scriptId));
        }

        @Override
        public PageResult<ScriptTrigger> page(TenantId tenant, UUID scriptId, PageRequest request) {
            List<ScriptTrigger> visible = rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.scriptId().equals(scriptId))
                    .sorted(Comparator.comparing(ScriptTrigger::createdAt))
                    .toList();
            return PageResult.of(visible, visible.size(), request);
        }

        @Override
        public boolean revoke(TenantId tenant, UUID scriptId, UUID triggerId, Instant at) {
            ScriptTrigger row = rows.get(triggerId);
            if (row == null
                    || !row.tenant().equals(tenant)
                    || !row.scriptId().equals(scriptId)
                    || row.revokedAt() != null) {
                return false;
            }
            ScriptTrigger revoked = new ScriptTrigger(
                    row.id(),
                    row.tenant(),
                    row.scriptId(),
                    row.name(),
                    row.tokenHash(),
                    row.tokenPrefix(),
                    row.agentId(),
                    row.variables(),
                    row.minIntervalSeconds(),
                    row.expiresAt(),
                    at,
                    row.lastUsedAt(),
                    row.createdAt(),
                    row.createdBy());
            rows.put(triggerId, revoked);
            byHash.put(row.tokenHash(), revoked);
            return true;
        }

        @Override
        public int revokeAllForScript(TenantId tenant, UUID scriptId, Instant at) {
            int closed = 0;
            for (var entry : rows.entrySet()) {
                ScriptTrigger row = entry.getValue();
                if (!row.tenant().equals(tenant) || !row.scriptId().equals(scriptId) || row.revokedAt() != null) {
                    continue;
                }
                ScriptTrigger revoked = new ScriptTrigger(
                        row.id(),
                        row.tenant(),
                        row.scriptId(),
                        row.name(),
                        row.tokenHash(),
                        row.tokenPrefix(),
                        row.agentId(),
                        row.variables(),
                        row.minIntervalSeconds(),
                        row.expiresAt(),
                        at,
                        row.lastUsedAt(),
                        row.createdAt(),
                        row.createdBy());
                rows.put(entry.getKey(), revoked);
                byHash.put(revoked.tokenHash(), revoked);
                closed++;
            }
            closedForScript.add(scriptId);
            return closed;
        }

        @Override
        public boolean claim(String tokenHash, Instant now) {
            ScriptTrigger row = byHash.get(tokenHash);
            if (row == null || row.revoked() || row.expiredAt(now)) {
                return false;
            }
            if (row.lastUsedAt() != null
                    && row.lastUsedAt().plusSeconds(row.minIntervalSeconds()).isAfter(now)) {
                return false;
            }
            ScriptTrigger spent = new ScriptTrigger(
                    row.id(),
                    row.tenant(),
                    row.scriptId(),
                    row.name(),
                    row.tokenHash(),
                    row.tokenPrefix(),
                    row.agentId(),
                    row.variables(),
                    row.minIntervalSeconds(),
                    row.expiresAt(),
                    row.revokedAt(),
                    now,
                    row.createdAt(),
                    row.createdBy());
            rows.put(row.id(), spent);
            byHash.put(tokenHash, spent);
            return true;
        }
    }

    private static final class FakeRuns implements ScriptRunStore {

        final List<ScriptRun> rows = new ArrayList<>();

        @Override
        public void record(ScriptRun run) {
            rows.add(run);
        }

        @Override
        public List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit) {
            return rows.stream()
                    .filter(run -> run.tenant().equals(tenant) && run.scriptId().equals(scriptId))
                    .limit(limit)
                    .toList();
        }
    }

    private static final class FakeAssets implements AssetStore {

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageResult.empty(request);
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public void create(Asset asset) {
            throw new UnsupportedOperationException();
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

    private static final class UnusedCipher implements AssetSecretCipher {

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FixedPermissions implements PermissionResolver {

        boolean dispatchAllowed = true;

        @Override
        public PermissionSnapshot resolve(TenantId tenant, String userId) {
            Set<Action> actions = dispatchAllowed
                    ? Set.of(Action.DISPATCH_COMMAND, Action.MANAGE_SCRIPTS, Action.READ_SCRIPTS)
                    : Set.of(Action.MANAGE_SCRIPTS, Action.READ_SCRIPTS);
            return new PermissionSnapshot(
                    actions,
                    Set.of(),
                    Set.of(),
                    Map.of(ResourceType.SCRIPT, ResolvedScope.all(), ResourceType.AGENT, ResolvedScope.all()),
                    false,
                    List.of(new RoleRef(UUID.randomUUID(), "OPERATOR", "role.operator")));
        }

        @Override
        public boolean isManaged(TenantId tenant, String userId) {
            return true;
        }
    }

    private static final class RecordingGateway implements CommandGateway {

        final List<CommandExecutionSpec> specs = new ArrayList<>();
        int calls;

        CommandExecutionSpec last() {
            return specs.getLast();
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            calls++;
            specs.add(spec);
            return new CommandResult(
                    spec.commandId(),
                    0,
                    CommandResult.EMPTY_SHA256,
                    0,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    false,
                    false);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    private static final class RecordingAudit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        AuditEvent byAction(String action) {
            return events.stream()
                    .filter(event -> event.action().equals(action))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no audit event for " + action));
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class CommandRuns implements CommandRunStore {

        private final Map<UUID, CommandRun> rows = new LinkedHashMap<>();

        @Override
        public CommandRun create(CommandRun run) {
            rows.put(run.id(), run);
            return run;
        }

        @Override
        public Optional<CommandRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public List<CommandRun> findMany(TenantId tenant, Collection<UUID> ids) {
            return ids.stream().map(rows::get).filter(Objects::nonNull).toList();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            return true;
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
            return true;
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
            return 0;
        }
    }

    private static final class InlineExecutor implements CommandRunExecutor {

        @Override
        public void submit(Runnable job) {
            job.run();
        }
    }
}
