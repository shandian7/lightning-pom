package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.Script;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.service.ServiceDefinition;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceDraft;
import com.lightningpom.core.service.ServiceEnvironmentCipher;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.core.service.ServiceNameTakenException;
import com.lightningpom.core.service.ServiceNotFoundException;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The service domain's writes and reads (M14-3): the row is the truth and an offline machine does not refuse it,
 * a state change needs a live machine, the environment is sealed before storage and opened only on the frame, and
 * the runtime mirror accepts evidence only for this tenant's own service on the agent that reported it.
 */
class ServiceUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final UUID AGENT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final AgentId AGENT = new AgentId(AGENT_ID);

    private final Definitions definitions = new Definitions();
    private final Runtimes runtimes = new Runtimes();
    private final Agents agents = new Agents();
    private final Gateway gateway = new Gateway();
    private final RecordingAudit audit = new RecordingAudit();
    private final DirectUnitOfWork unitOfWork = new DirectUnitOfWork();
    private final ScriptStore scripts = new EmptyScripts();

    private final CreateServiceUseCase create =
            new CreateServiceUseCase(definitions, new FakeCipher(), agents, gateway, audit, unitOfWork, scripts);
    private final UpdateServiceUseCase update =
            new UpdateServiceUseCase(definitions, new FakeCipher(), agents, gateway, audit, unitOfWork, scripts);
    private final DeleteServiceUseCase delete =
            new DeleteServiceUseCase(definitions, runtimes, agents, gateway, audit, unitOfWork);
    private final StartServiceUseCase start =
            new StartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, new AuditGapCounter());
    private final StopServiceUseCase stop =
            new StopServiceUseCase(definitions, agents, gateway, audit, unitOfWork, new AuditGapCounter());
    private final RestartServiceUseCase restart =
            new RestartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, new AuditGapCounter());
    private final GetServiceUseCase get = new GetServiceUseCase(definitions);
    private final GetServiceRuntimeUseCase getRuntime = new GetServiceRuntimeUseCase(runtimes);
    private final ReadServiceLogsUseCase readLogs = new ReadServiceLogsUseCase(definitions, agents, gateway);
    private final ClearServiceLogsUseCase clearLogs =
            new ClearServiceLogsUseCase(definitions, agents, gateway, audit, unitOfWork, new AuditGapCounter());
    private final ListServicesUseCase list = new ListServicesUseCase(definitions);
    private final ReconcileServicesUseCase reconcile =
            new ReconcileServicesUseCase(definitions, new FakeCipher(), agents, gateway);
    private final RecordServiceRuntimeUseCase record = new RecordServiceRuntimeUseCase(definitions, runtimes);

    ServiceUseCasesTest() {
        agents.rows.add(agent(AGENT_ID, "edge-1", null));
    }

    @Test
    void anOwnerRecordsAJarServiceAndTheChainNamesIt() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);

        assertEquals(1, created.version());
        assertEquals("sealed of 1 entries", created.environment().ciphertext());
        assertEquals(1, definitions.rows.size());
        assertEquals(1, gateway.definitions.size());
        ServiceDefinitionPayload delivered = gateway.definitions.getFirst();
        assertEquals(created.id().toString(), delivered.serviceId());
        assertEquals(Map.of("SPRING_PROFILES_ACTIVE", "prod"), delivered.environment());
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("service.create", event.action());
        assertEquals("service/" + created.id(), event.target());
        assertEquals("name=web agentId=" + AGENT_ID + " mode=JAR version=1", event.detail());
    }

    @Test
    void anOperatorMayWriteAndAnObserverMayOnlyRead() {
        create.create(OPERATOR, TENANT, jarDraft("web"), NOW);
        assertEquals(
                1, list.page(OBSERVER, TENANT, PageRequest.of(1, 20)).records().size());
        get.get(OBSERVER, TENANT, definitions.rows.values().iterator().next().id());

        assertThrows(AuthorizationException.class, () -> create.create(OBSERVER, TENANT, jarDraft("other"), NOW));
        assertThrows(AuthorizationException.class, () -> start.start(OBSERVER, TENANT, serviceId(), NOW));
        assertThrows(AuthorizationException.class, () -> delete.delete(OBSERVER, TENANT, serviceId(), "web", NOW));
    }

    @Test
    void aWriteToAnOfflineAgentStandsAndIsDeliveredOnTheNextConnect() {
        gateway.offline = true;

        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);

        assertEquals(1, definitions.rows.size());
        assertEquals(1, audit.events.size());
        assertEquals(1, gateway.attempts);
        assertTrue(gateway.definitions.isEmpty(), "an offline agent received nothing, and the row still stands");
        assertTrue(definitions.find(TENANT, created.id()).isPresent());
    }

    @Test
    void anAgentsExplicitRefusalIsNotSwallowed() {
        gateway.refuse = true;

        assertThrows(ServiceRejectedException.class, () -> create.create(OWNER, TENANT, jarDraft("web"), NOW));
        assertEquals(1, definitions.rows.size(), "the row is the truth even when the agent disagrees");
    }

    @Test
    void anEditMovesTheVersionAndCannotMoveTheMachine() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);

        ServiceDefinition edited = update.update(OPERATOR, TENANT, created.id(), fileDraft("web-2"), NOW.plusMillis(1));

        assertEquals(2, edited.version());
        assertEquals(ServiceRunMode.FILE, edited.runMode());
        assertEquals("run.sh", edited.command());
        assertEquals(2, gateway.definitions.getLast().version());
        assertEquals("service.update", audit.events.getLast().action());

        ServiceDraft moved = new ServiceDraft(
                UUID.randomUUID(),
                "web-3",
                ServiceRunMode.JAR,
                "com.acme.Main",
                null,
                null,
                null,
                null,
                "/srv/app",
                Map.of(),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5);
        assertThrows(IllegalArgumentException.class, () -> update.update(OWNER, TENANT, created.id(), moved, NOW));
        assertThrows(
                ServiceNotFoundException.class,
                () -> update.update(OWNER, TENANT, UUID.randomUUID(), jarDraft("none"), NOW));
    }

    @Test
    void aDeleteNeedsTheNameEchoedAndForgetsTheRuntimeMirror() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        runtimes.rows.put(
                created.id(),
                new ServiceRuntime(
                        TENANT,
                        created.id(),
                        AGENT_ID,
                        ServiceDesiredState.RUNNING,
                        ServiceActualState.RUNNING,
                        42L,
                        null,
                        0,
                        List.of(),
                        null,
                        NOW,
                        1));

        assertThrows(IllegalArgumentException.class, () -> delete.delete(OWNER, TENANT, created.id(), "wrong", NOW));
        assertEquals(1, definitions.rows.size());

        delete.delete(OWNER, TENANT, created.id(), "web", NOW);
        assertEquals(0, definitions.rows.size());
        assertTrue(runtimes.rows.isEmpty(), "the mirror goes with the definition");
        assertEquals("service.delete", audit.events.getLast().action());
        assertEquals(created.id().toString(), gateway.deleted.getLast().serviceId());
        assertEquals(2, gateway.deleted.getLast().version());

        assertThrows(ServiceNotFoundException.class, () -> delete.delete(OWNER, TENANT, created.id(), "web", NOW));
    }

    @Test
    void aDeleteWhileTheAgentIsOfflineStillForgetsTheRow() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        gateway.offline = true;

        delete.delete(OWNER, TENANT, created.id(), "web", NOW);

        assertEquals(0, definitions.rows.size());
        assertTrue(gateway.deleted.isEmpty(), "the reconcile on the next connect tells the agent to forget");
    }

    @Test
    void startStopAndRestartEachNameTheirVerb() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);

        start.start(OPERATOR, TENANT, created.id(), NOW);
        stop.stop(OPERATOR, TENANT, created.id(), NOW);
        restart.restart(OPERATOR, TENANT, created.id(), NOW);

        assertEquals(List.of(ServiceAction.START, ServiceAction.STOP, ServiceAction.RESTART), gateway.actions);
        assertEquals(
                List.of("service.start", "service.stop", "service.restart"),
                audit.events.stream()
                        .map(AuditEvent::action)
                        .filter(action -> !action.equals("service.create"))
                        .toList());
    }

    @Test
    void aStateChangeNeedsALiveMachine() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        gateway.offline = true;

        assertThrows(AgentUnreachableException.class, () -> start.start(OWNER, TENANT, created.id(), NOW));
        assertThrows(AgentUnreachableException.class, () -> stop.stop(OWNER, TENANT, created.id(), NOW));
        assertThrows(AgentUnreachableException.class, () -> restart.restart(OWNER, TENANT, created.id(), NOW));
        assertEquals(1, audit.events.size(), "no action reached the chain, so none may claim it happened");
    }

    @Test
    void aRuntimeReportIsMirroredOnlyForThisTenantsOwnServiceOnTheReportingAgent() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);

        record.record(TENANT, runtimeReport(created.id().toString(), AGENT_ID.toString(), 3));
        ServiceRuntime mirrored = runtimes.rows.get(created.id());
        assertEquals(ServiceActualState.FAILED, mirrored.actualState());
        assertEquals(3, mirrored.restartCount());
        assertEquals(List.of(1_700_000_000_000L, 1_700_000_000_001L), mirrored.crashTimestamps());
        assertEquals(1, mirrored.definitionVersion());

        record.record(TENANT, runtimeReport(UUID.randomUUID().toString(), AGENT_ID.toString(), 0));
        record.record(
                TENANT, runtimeReport(created.id().toString(), UUID.randomUUID().toString(), 1));
        assertEquals(1, runtimes.rows.size(), "an unknown service or a foreign agent is dropped, not mirrored");
        assertEquals(3, runtimes.rows.get(created.id()).restartCount());

        assertEquals(
                ServiceActualState.FAILED,
                getRuntime.get(OBSERVER, TENANT, created.id()).actualState());
        assertNull(getRuntime.get(OBSERVER, TENANT, UUID.randomUUID()), "no mirror is a null, not a 404");
    }

    @Test
    void aReaderSeesTheBoundedTailButOnlyWithinTheFramesOwnLimit() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        gateway.tailText = "one\ntwo";
        gateway.tailTruncated = true;
        gateway.tailLineCount = 2;

        ServiceLogTail tail = readLogs.read(OBSERVER, TENANT, created.id(), 20);
        assertEquals("one\ntwo", tail.text());
        assertTrue(tail.truncated());
        assertEquals(2, tail.lines());
        assertEquals(20, gateway.lastTailLines);

        assertThrows(IllegalArgumentException.class, () -> readLogs.read(OBSERVER, TENANT, created.id(), 0));
        assertThrows(IllegalArgumentException.class, () -> readLogs.read(OBSERVER, TENANT, created.id(), 2_001));
        assertThrows(ServiceNotFoundException.class, () -> readLogs.read(OBSERVER, TENANT, UUID.randomUUID(), 10));
    }

    @Test
    void clearingEchoesTheNameAndTheChainNamesTheFileCount() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        gateway.cleared = 3;

        assertThrows(IllegalArgumentException.class, () -> clearLogs.clear(OWNER, TENANT, created.id(), "wrong", NOW));
        assertThrows(AuthorizationException.class, () -> clearLogs.clear(OBSERVER, TENANT, created.id(), "web", NOW));

        assertEquals(3, clearLogs.clear(OPERATOR, TENANT, created.id(), "web", NOW));
        AuditEvent event = audit.events.getLast();
        assertEquals("service.logs.clear", event.action());
        assertEquals("service/" + created.id(), event.target());
        assertEquals("name=web files=3", event.detail());
    }

    @Test
    void clearingNeedsALiveMachineAndBooksNothingWhenItCannotReach() {
        ServiceDefinition created = create.create(OWNER, TENANT, jarDraft("web"), NOW);
        gateway.offline = true;

        assertThrows(AgentUnreachableException.class, () -> clearLogs.clear(OWNER, TENANT, created.id(), "web", NOW));
        assertTrue(
                audit.events.stream().noneMatch(event -> event.action().equals("service.logs.clear")),
                "no event may claim a clear that never reached the machine");
    }

    @Test
    void theReconcileReDeliversEveryDefinitionWithItsOpenedEnvironment() {
        ServiceDefinition first = create.create(OWNER, TENANT, jarDraft("one"), NOW);
        create.create(OWNER, TENANT, fileDraft("two"), NOW);
        gateway.definitions.clear();

        reconcile.reconcile(TENANT, AGENT);

        assertEquals(2, gateway.definitions.size());
        assertEquals(
                List.of("one", "two"),
                gateway.definitions.stream().map(ServiceDefinitionPayload::name).toList());
        assertEquals(
                Map.of("SPRING_PROFILES_ACTIVE", "prod"),
                gateway.definitions.stream()
                        .filter(payload -> payload.name().equals("one"))
                        .findFirst()
                        .orElseThrow()
                        .environment());
        assertEquals(first.id().toString(), gateway.definitions.getFirst().serviceId());
    }

    @Test
    void theReconcileStopsAtAnUnreachableAgentAndSkipsARevokedOne() {
        create.create(OWNER, TENANT, jarDraft("one"), NOW);
        create.create(OWNER, TENANT, fileDraft("two"), NOW);
        gateway.definitions.clear();
        gateway.attempts = 0;
        gateway.offline = true;

        reconcile.reconcile(TENANT, AGENT);
        assertEquals(1, gateway.attempts, "the first delivery already says the machine is gone");

        gateway.offline = false;
        gateway.attempts = 0;
        agents.rows.set(0, agent(AGENT_ID, "edge-1", NOW));
        reconcile.reconcile(TENANT, AGENT);
        assertEquals(0, gateway.attempts, "a revoked machine is not a delivery target");
    }

    @Test
    void aRejectedDefinitionDoesNotStopTheRestOfTheSnapshot() {
        create.create(OWNER, TENANT, jarDraft("one"), NOW);
        create.create(OWNER, TENANT, fileDraft("two"), NOW);
        gateway.definitions.clear();
        gateway.attempts = 0;
        gateway.rejectOnce = true;

        reconcile.reconcile(TENANT, AGENT);

        assertEquals(2, gateway.attempts, "one stale row must not keep the rest of the snapshot off the machine");
        assertEquals(1, gateway.definitions.size());
    }

    @Test
    void theWireShapeRefusesAMalformedDefinitionBeforeAnyWrite() {
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        OWNER,
                        TENANT,
                        new ServiceDraft(
                                AGENT_ID,
                                "jar",
                                ServiceRunMode.JAR,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "/srv",
                                Map.of(),
                                ServiceRestartPolicy.ON_FAILURE,
                                false,
                                10L * 1024 * 1024,
                                5),
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        OWNER,
                        TENANT,
                        new ServiceDraft(
                                AGENT_ID,
                                "script",
                                ServiceRunMode.SCRIPT,
                                null,
                                null,
                                null,
                                null,
                                UUID.randomUUID(),
                                "/srv",
                                Map.of(),
                                ServiceRestartPolicy.ON_FAILURE,
                                false,
                                10L * 1024 * 1024,
                                5),
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        OWNER,
                        TENANT,
                        new ServiceDraft(
                                AGENT_ID,
                                "nul",
                                ServiceRunMode.FILE,
                                null,
                                null,
                                null,
                                "echo \0",
                                null,
                                "/srv",
                                Map.of(),
                                ServiceRestartPolicy.ON_FAILURE,
                                false,
                                10L * 1024 * 1024,
                                5),
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        OWNER,
                        TENANT,
                        new ServiceDraft(
                                AGENT_ID,
                                "env",
                                ServiceRunMode.FILE,
                                null,
                                null,
                                null,
                                "run.sh",
                                null,
                                "/srv",
                                Map.of("not a shell name", "value"),
                                ServiceRestartPolicy.ON_FAILURE,
                                false,
                                10L * 1024 * 1024,
                                5),
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        OWNER,
                        TENANT,
                        new ServiceDraft(
                                new UUID(0, 0),
                                "x".repeat(129),
                                ServiceRunMode.FILE,
                                null,
                                null,
                                null,
                                "run.sh",
                                null,
                                "/srv",
                                Map.of(),
                                ServiceRestartPolicy.ON_FAILURE,
                                false,
                                10L * 1024 * 1024,
                                5),
                        NOW));
        assertEquals(0, definitions.rows.size());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aSecondNameOnOneAgentIsAClashAndAnotherAgentMayReuseIt() {
        UUID otherAgent = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
        agents.rows.add(agent(otherAgent, "edge-2", null));
        create.create(OWNER, TENANT, jarDraft("web"), NOW);

        assertThrows(ServiceNameTakenException.class, () -> create.create(OWNER, TENANT, jarDraft("web"), NOW));
        create.create(OWNER, TENANT, jarDraft("web", otherAgent), NOW);
        assertEquals(2, definitions.rows.size());
    }

    @Test
    void aFailedTransactionLeavesNoDefinitionRowBehind() {
        CreateServiceUseCase broken = new CreateServiceUseCase(
                definitions,
                new FakeCipher(),
                agents,
                gateway,
                audit,
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        throw new IllegalStateException("the database is gone");
                    }
                },
                scripts);

        assertThrows(IllegalStateException.class, () -> broken.create(OWNER, TENANT, jarDraft("web"), NOW));
        assertEquals(0, definitions.rows.size());
        assertEquals(0, gateway.attempts, "nothing is delivered for a write that did not commit");
    }

    private UUID serviceId() {
        return definitions.rows.keySet().iterator().next();
    }

    private static AgentRecord agent(UUID id, String name, Instant revokedAt) {
        return new AgentRecord(new AgentId(id), TENANT, name, "key", "1.0", NOW, NOW, revokedAt);
    }

    private static ServiceDraft jarDraft(String name) {
        return jarDraft(name, AGENT_ID);
    }

    private static ServiceDraft jarDraft(String name, UUID agentId) {
        return new ServiceDraft(
                agentId,
                name,
                ServiceRunMode.JAR,
                "com.acme.Main",
                "-Xmx128m",
                "--port 8080",
                null,
                null,
                "/srv/app",
                Map.of("SPRING_PROFILES_ACTIVE", "prod"),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5);
    }

    @Test
    void aScriptIdFromOutsideTheTenantIsRefusedOnWrite() {
        ServiceDraft foreign = new ServiceDraft(
                AGENT_ID,
                "web",
                ServiceRunMode.JAR,
                "com.acme.Main",
                null,
                null,
                null,
                UUID.randomUUID(),
                "/srv/app",
                Map.of(),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5);
        assertThrows(IllegalArgumentException.class, () -> create.create(OWNER, TENANT, foreign, NOW));
        assertEquals(0, definitions.rows.size());
    }

    private static ServiceDraft fileDraft(String name) {
        return new ServiceDraft(
                AGENT_ID,
                name,
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "run.sh",
                null,
                "/srv/app",
                Map.of(),
                ServiceRestartPolicy.ALWAYS,
                true,
                4L * 1024 * 1024,
                3);
    }

    private static ServiceRuntimeReport runtimeReport(String serviceId, String agentId, int restarts) {
        return new ServiceRuntimeReport(
                serviceId,
                agentId,
                ServiceDesiredState.RUNNING,
                ServiceActualState.FAILED,
                null,
                137,
                restarts,
                List.of(1_700_000_000_000L, 1_700_000_000_001L),
                "process exited 137",
                NOW.toEpochMilli(),
                1);
    }

    static class Definitions implements ServiceDefinitionStore {
        final Map<UUID, ServiceDefinition> rows = new LinkedHashMap<>();

        @Override
        public PageResult<ServiceDefinition> page(
                TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
            List<ServiceDefinition> visible = rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .filter(row -> scope.allows(row.agentId(), null, callerId))
                    .sorted(Comparator.comparing(ServiceDefinition::name))
                    .toList();
            int from = (int) Math.min(request.offset(), visible.size());
            int to = Math.min(from + request.size(), visible.size());
            return PageResult.of(visible.subList(from, to), visible.size(), request);
        }

        @Override
        public Optional<ServiceDefinition> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public List<ServiceDefinition> listByAgent(TenantId tenant, UUID agentId) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.agentId().equals(agentId))
                    .sorted(Comparator.comparing(ServiceDefinition::name))
                    .toList();
        }

        @Override
        public void create(ServiceDefinition definition) {
            boolean clash = rows.values().stream()
                    .anyMatch(row -> row.tenant().equals(definition.tenant())
                            && row.agentId().equals(definition.agentId())
                            && row.name().equals(definition.name()));
            if (clash) {
                throw new ServiceNameTakenException("taken: " + definition.name());
            }
            rows.put(definition.id(), definition);
        }

        @Override
        public void update(ServiceDefinition definition) {
            rows.put(definition.id(), definition);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            ServiceDefinition row = rows.get(id);
            if (row == null || !row.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(id);
            return true;
        }
    }

    static class Runtimes implements ServiceRuntimeStore {
        final Map<UUID, ServiceRuntime> rows = new LinkedHashMap<>();

        @Override
        public Optional<ServiceRuntime> find(TenantId tenant, UUID serviceId) {
            return Optional.ofNullable(rows.get(serviceId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public List<ServiceRuntime> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public void upsert(ServiceRuntime runtime) {
            rows.put(runtime.serviceId(), runtime);
        }

        @Override
        public boolean delete(TenantId tenant, UUID serviceId) {
            ServiceRuntime row = rows.get(serviceId);
            if (row == null || !row.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(serviceId);
            return true;
        }
    }

    static class Agents implements AgentStore {
        final List<AgentRecord> rows = new ArrayList<>();

        @Override
        public void save(AgentRecord agent) {
            rows.add(agent);
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.name().equals(name))
                    .findFirst();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return rows.stream().filter(row -> row.tenant().equals(tenant)).toList();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {}

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    static class Gateway implements ServiceGateway {
        final List<ServiceDefinitionPayload> definitions = new ArrayList<>();
        final List<Deleted> deleted = new ArrayList<>();
        final List<ServiceAction> actions = new ArrayList<>();
        boolean offline;
        boolean refuse;
        boolean rejectOnce;
        int attempts;
        String tailText = "";
        boolean tailTruncated;
        int tailLineCount;
        int cleared;
        int lastTailLines;

        @Override
        public void deliverDefinition(AgentRecord agent, ServiceDefinitionPayload payload) {
            attempts++;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            if (rejectOnce) {
                rejectOnce = false;
                throw new ServiceRejectedException("refused once");
            }
            if (refuse) {
                throw new ServiceRejectedException("refused");
            }
            definitions.add(payload);
        }

        @Override
        public void deleteDefinition(AgentRecord agent, String serviceId, long version) {
            attempts++;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            deleted.add(new Deleted(serviceId, version));
        }

        @Override
        public void control(AgentRecord agent, String serviceId, ServiceAction action) {
            attempts++;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            actions.add(action);
        }

        @Override
        public ServiceLogTail tailLogs(AgentRecord agent, String serviceId, int tailLines) {
            attempts++;
            lastTailLines = tailLines;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            return new ServiceLogTail(tailText, tailTruncated, tailLineCount);
        }

        @Override
        public int clearLogs(AgentRecord agent, String serviceId) {
            attempts++;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            return cleared;
        }

        record Deleted(String serviceId, long version) {}
    }

    /** Seals to a readable summary of the map; the real envelope's format is the adapter test's business. */
    static class FakeCipher implements ServiceEnvironmentCipher {
        @Override
        public SealedSecret seal(Map<String, String> environment) {
            return new SealedSecret("sealed of " + environment.size() + " entries", 1);
        }

        @Override
        public Map<String, String> open(SealedSecret sealed) {
            return sealed.ciphertext().equals("sealed of 1 entries")
                    ? Map.of("SPRING_PROFILES_ACTIVE", "prod")
                    : Map.of();
        }
    }

    static class RecordingAudit implements AuditRecorder {
        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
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

    static final class DirectUnitOfWork implements UnitOfWork {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }

    /** Service fixtures carry no script id, so the tenant check never resolves one here. */
    static final class EmptyScripts implements ScriptStore {
        @Override
        public PageResult<Script> page(
                TenantId tenant,
                com.lightningpom.core.security.ResolvedScope scope,
                String callerId,
                String query,
                PageRequest request) {
            return PageResult.empty(request);
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public void create(Script script) {
            throw new UnsupportedOperationException();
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
}
