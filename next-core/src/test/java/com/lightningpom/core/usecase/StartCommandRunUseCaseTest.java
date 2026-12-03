package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunNotFoundException;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The asynchronous command slice: the row exists before the machine is asked, the caller gets a 202-shaped
 * handle, and the terminal state is the run's own answer. The executor is inline here so the test reads the
 * final row without sleeping; the production executor is a virtual thread.
 */
class StartCommandRunUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    private final Runs runs = new Runs();
    private final RecordingAudit audit = new RecordingAudit();

    @Test
    void startCreatesTheRowAndTheWorkerFinishesIt() {
        UseCase useCase = useCase(new FixedGateway(0, false, false));

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-ok", "build", "."), NOW);

        assertEquals(CommandRunStatus.QUEUED, accepted.status(), "the 202 body is the queued row");
        CommandRun stored = runs.find(HOME, accepted.id()).orElseThrow();
        assertEquals(CommandRunStatus.SUCCEEDED, stored.status());
        assertEquals(0, stored.exitCode());
        assertEquals(3, stored.terminalSequence());

        var snapshot = new ViewCommandRunUseCase(runs).view(operator(), HOME, AGENT, accepted.id(), 0, 100);
        assertEquals(3, snapshot.events().size());
        assertEquals(CommandRunStatus.SUCCEEDED, snapshot.run().status());
        assertEquals(
                1,
                new ViewCommandRunUseCase(runs)
                        .view(operator(), HOME, AGENT, accepted.id(), 2, 100)
                        .events()
                        .size());
    }

    @Test
    void aTimeoutIsATerminalStateNotAnUnknown() {
        UseCase useCase = useCase(new ThrowingGateway(spec -> {
            throw new CommandTimedOutException("no result");
        }));

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-timeout", null, null), NOW);

        assertEquals(
                CommandRunStatus.TIMED_OUT,
                runs.find(HOME, accepted.id()).orElseThrow().status());
    }

    @Test
    void aLostResultIsAFailedRunWithAReason() {
        UseCase useCase = useCase(new ThrowingGateway(spec -> {
            throw new CommandResultLostException("gone");
        }));

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-lost", null, null), NOW);
        CommandRun stored = runs.find(HOME, accepted.id()).orElseThrow();

        assertEquals(CommandRunStatus.FAILED, stored.status());
        assertEquals(CommandRun.RESULT_LOST, stored.failureReason());
    }

    @Test
    void anUnreachableAgentIsAFailedRunWithAReason() {
        UseCase useCase = useCase(new ThrowingGateway(spec -> {
            throw new AgentUnreachableException("no session");
        }));

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-offline", null, null), NOW);
        CommandRun stored = runs.find(HOME, accepted.id()).orElseThrow();

        assertEquals(CommandRunStatus.FAILED, stored.status());
        assertEquals(CommandRun.AGENT_UNREACHABLE, stored.failureReason());
    }

    @Test
    void theRunCarriesTheRootTheCallerNamed() {
        RecordingGateway gateway = new RecordingGateway(null);
        UseCase useCase = useCase(gateway);

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-v2", "build", "."), NOW);

        CommandRun stored = runs.find(HOME, accepted.id()).orElseThrow();
        assertEquals(CommandRunStatus.SUCCEEDED, stored.status());
        assertEquals("c-v2", gateway.last.commandId());
        assertEquals("build", gateway.last.rootId());
        assertEquals(".", gateway.last.relativePath());
    }

    /** The documented exception: a command with no root is not given one on the way out. */
    @Test
    void aRootlessRunReachesTheAgentAsItWasBuilt() {
        RecordingGateway gateway = new RecordingGateway(null);
        UseCase useCase = useCase(gateway);

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-script", null, null), NOW);

        assertEquals(
                CommandRunStatus.SUCCEEDED,
                runs.find(HOME, accepted.id()).orElseThrow().status());
        assertNull(gateway.last.rootId());
        assertNull(gateway.last.relativePath());
    }

    @Test
    void anAgentWithoutThePolicyFailsWithItsOwnReason() {
        RecordingGateway gateway = new RecordingGateway(new AgentPolicyUnsupportedException("edge-1"));
        UseCase useCase = useCase(gateway);

        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-old", "build", "."), NOW);

        CommandRun stored = runs.find(HOME, accepted.id()).orElseThrow();
        assertEquals(CommandRunStatus.FAILED, stored.status());
        assertEquals(CommandRun.AGENT_POLICY_UNSUPPORTED, stored.failureReason());
    }

    @Test
    void aRunForAnotherMachineIsNotFound() {
        UseCase useCase = useCase(new FixedGateway(0, false, false));
        CommandRun accepted = useCase.start(operator(), HOME, AGENT, spec("c-private", null, null), NOW);

        assertThrows(
                CommandRunNotFoundException.class,
                () -> new ViewCommandRunUseCase(runs).view(operator(), HOME, AgentId.random(), accepted.id(), 0, 100));
    }

    private UseCase useCase(CommandGateway gateway) {
        DispatchCommandUseCase dispatch = new DispatchCommandUseCase(
                new FixedAgentStore(agent()), gateway, audit, NoTransactionUnitOfWork.INSTANCE);
        return new UseCase(dispatch, runs, new InlineExecutor());
    }

    private static CommandExecutionSpec spec(String id, String rootId, String relativePath) {
        return new CommandExecutionSpec(
                id, List.of("echo", "ok"), rootId, relativePath, 1_000, Map.of(), List.of(), null);
    }

    private static Principal operator() {
        return new Principal("operator-1", HOME, Set.of(Role.OPERATOR));
    }

    private static AgentRecord agent() {
        return new AgentRecord(AGENT, HOME, "edge-1", "00", "1.0", NOW, NOW, null);
    }

    private record UseCase(DispatchCommandUseCase dispatch, CommandRunStore runs, CommandRunExecutor executor) {

        CommandRun start(Principal caller, TenantId tenant, AgentId agent, CommandExecutionSpec spec, Instant now) {
            return new StartCommandRunUseCase(
                            new FixedAgentStore(agent()), dispatch, runs, executor, Clock.fixed(NOW, ZoneOffset.UTC))
                    .start(caller, tenant, agent, spec, now);
        }
    }

    private record FixedAgentStore(AgentRecord agent) implements AgentStore {

        @Override
        public void save(AgentRecord ignored) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return tenant.equals(agent.tenant()) && id.equals(agent.id()) ? Optional.of(agent) : Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class FixedGateway implements CommandGateway {

        private final int exit;
        private final boolean timedOut;
        private final boolean incomplete;

        FixedGateway(int exit, boolean timedOut, boolean incomplete) {
            this.exit = exit;
            this.timedOut = timedOut;
            this.incomplete = incomplete;
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            return new CommandResult(
                    spec.commandId(),
                    exit,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    timedOut,
                    incomplete);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    /** Answers the frame and records what the use case asked it to send. */
    private static final class RecordingGateway implements CommandGateway {

        private final RuntimeException failure;
        private CommandExecutionSpec last;

        RecordingGateway(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            this.last = spec;
            if (failure != null) {
                throw failure;
            }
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

    private static final class ThrowingGateway implements CommandGateway {

        private final Consumer<CommandExecutionSpec> failure;

        ThrowingGateway(Consumer<CommandExecutionSpec> failure) {
            this.failure = failure;
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            failure.accept(spec);
            throw new AssertionError("the stub must throw");
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    private static final class InlineExecutor implements CommandRunExecutor {

        @Override
        public void submit(Runnable job) {
            job.run();
        }
    }

    private static final class Runs implements CommandRunStore {

        private final Map<UUID, CommandRun> rows = new LinkedHashMap<>();

        @Override
        public CommandRun create(CommandRun run) {
            rows.put(run.id(), run);
            return run;
        }

        @Override
        public Optional<CommandRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public List<CommandRun> findMany(TenantId tenant, Collection<UUID> ids) {
            return ids.stream()
                    .map(rows::get)
                    .filter(Objects::nonNull)
                    .filter(row -> row.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            CommandRun row = rows.get(id);
            if (row == null || row.status() != CommandRunStatus.QUEUED) {
                return false;
            }
            rows.put(
                    id,
                    new CommandRun(
                            row.id(),
                            row.tenant(),
                            row.agent(),
                            row.actor(),
                            row.commandId(),
                            row.scriptId(),
                            CommandRunStatus.RUNNING,
                            null,
                            null,
                            null,
                            0,
                            null,
                            0,
                            false,
                            false,
                            row.createdAt(),
                            startedAt,
                            null));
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
            CommandRun row = rows.get(id);
            if (row == null || row.status().isTerminal()) {
                return false;
            }
            rows.put(
                    id,
                    new CommandRun(
                            row.id(),
                            row.tenant(),
                            row.agent(),
                            row.actor(),
                            row.commandId(),
                            row.scriptId(),
                            status,
                            failureReason,
                            exitCode,
                            stdoutSha256,
                            stdoutBytes,
                            stderrSha256,
                            stderrBytes,
                            truncated,
                            outputIncomplete,
                            row.createdAt(),
                            row.startedAt(),
                            finishedAt));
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
}
