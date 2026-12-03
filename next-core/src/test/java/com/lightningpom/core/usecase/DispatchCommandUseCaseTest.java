package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.security.CommandRejectedException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * What the dispatch record has to keep when the argv is longer than the detail column.
 *
 * <p>The column is bounded at {@link AuditEvent#MAX_DETAIL_CHARS}, and the writer used to put
 * {@code argv} before the outcome, so a command carrying a classpath could clip away {@code exit},
 * the byte counts, {@code truncated} and {@code timedOut} - the four facts an operator reads the
 * row for. The order is now the claim: the result comes first and the argv is the part that may be
 * cut. The long-argv case below is the witness; the short one pins the exact sentence.
 */
class DispatchCommandUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    private final RecordingAudit audit = new RecordingAudit();
    private final DispatchCommandUseCase useCase =
            new DispatchCommandUseCase(new FixedAgentStore(agent()), new FixedGateway(), audit, new DirectUnitOfWork());

    @Test
    void aDeniedArgvIsRefusedBeforeItReachesTheMachine() {
        FixedGateway gateway = new FixedGateway();
        RecordingAudit refusalAudit = new RecordingAudit();
        DispatchCommandUseCase guarded = new DispatchCommandUseCase(
                new FixedAgentStore(agent()),
                gateway,
                refusalAudit,
                new DirectUnitOfWork(),
                new AuditGapCounter(),
                new CommandGuardPolicy(true, List.of("mkfs")));

        CommandRejectedException refused = assertThrows(
                CommandRejectedException.class,
                () -> guarded.dispatch(
                        operator(), HOME, AGENT, command("c-deny", List.of("sh", "-c", "mkfs", "/")), NOW));

        assertEquals("mkfs", refused.reason());
        assertEquals(0, gateway.calls, "a refused command must never be sent to the agent");
        assertEquals(DispatchCommandUseCase.REJECTED_ACTION, refusalAudit.last.action());
        assertTrue(refusalAudit.last.detail().contains("reason=mkfs"));
        assertTrue(refusalAudit.last.detail().contains("argv=[sh, -c, mkfs, /]"));
    }

    @Test
    void theOutcomeComesBeforeTheArgv() {
        useCase.dispatch(operator(), HOME, AGENT, command("c-short", List.of("echo", "hello")), NOW);

        assertEquals(
                "commandId=c-short exit=7 stdoutBytes=123 stderrBytes=4 truncated=true outputIncomplete=false timedOut=false"
                        + " cwd=unrooted envNames=[] envDigest=unknown policy=exec-policy/1 decision=allow"
                        + " argv=[echo, hello]",
                audit.last.detail());
        assertTrue(
                audit.last.detail().indexOf("exit=") < audit.last.detail().indexOf("argv="),
                "the outcome has to survive the column bound, so it is written first");
    }

    @Test
    void aLongArgvIsClippedButTheOutcomeIsNot() {
        String longArgument = "x".repeat(2_500);
        useCase.dispatch(operator(), HOME, AGENT, command("c-long", List.of("java", "-cp", longArgument)), NOW);

        String detail = audit.last.detail();
        assertEquals(AuditEvent.MAX_DETAIL_CHARS, detail.length(), "the writer owns the bound, not the caller");
        assertTrue(detail.startsWith("commandId=c-long "), detail.substring(0, Math.min(80, detail.length())));
        for (String fact : List.of("exit=7", "stdoutBytes=123", "stderrBytes=4", "truncated=true", "timedOut=false")) {
            assertTrue(detail.contains(fact), "the column bound clipped " + fact + " away: " + detail);
        }
        assertTrue(detail.contains("argv=[java, -cp, "), "the argv is still recorded up to the bound");
        assertFalse(
                detail.contains(longArgument),
                "the whole argv cannot fit the column, and pretending it does"
                        + " would mean one of the outcome fields was dropped");
    }

    @Test
    void aRedactedSubjectReplacesTheArgvInTheChainRow() {
        useCase.dispatch(
                operator(),
                HOME,
                AGENT,
                command("c-secret", List.of("sh", "-c", "mysql -p's3cr3t'")),
                NOW,
                "script/7b1d",
                null);

        String detail = audit.last.detail();
        assertEquals(
                "commandId=c-secret exit=7 stdoutBytes=123 stderrBytes=4 truncated=true outputIncomplete=false timedOut=false"
                        + " cwd=unrooted envNames=[] envDigest=unknown policy=exec-policy/1 decision=allow"
                        + " argvRedacted=script/7b1d",
                detail);
        assertFalse(detail.contains("s3cr3t"), "the credential must not reach a chain that the observer role reads");
        assertFalse(detail.contains("argv="), "the marker says why the argv is absent");
    }

    /**
     * A runner row is not a dispatchable machine: the refusal is a conflict here, where the operator asked,
     * not the session's NOT_SUPPORTED on the wire. The gateway is never touched - a machine that will answer
     * nothing should not be dialed just to be told that.
     */
    @Test
    void aRunnerIdIsRefusedBeforeTheGatewayIsDialed() {
        AgentRecord runner = new AgentRecord(AGENT, HOME, "build-1", "00", "1.0", NOW, NOW, null, SubjectKind.RUNNER);
        FixedGateway gateway = new FixedGateway();
        DispatchCommandUseCase useCase =
                new DispatchCommandUseCase(new FixedAgentStore(runner), gateway, audit, new DirectUnitOfWork());

        assertThrows(
                AgentNotDispatchableException.class,
                () -> useCase.dispatch(operator(), HOME, AGENT, command("c-runner", List.of("echo")), NOW));
        assertEquals(0, gateway.calls, "a machine that answers nothing is not dialed");
    }

    /**
     * The gap the chain cannot see: the command really ran, the bookkeeping transaction failed, and the
     * sequence number and head rolled back together. The result still has to reach the operator (the machine
     * is not going to un-run it), and the only evidence the loss happened is the instance counter that the
     * operations page reads.
     */
    @Test
    void aFailedAuditWriteReturnsTheResultAndTicksTheGapCounter() {
        AuditGapCounter gaps = new AuditGapCounter();
        RecordingAudit neverWritten = new RecordingAudit();
        UnitOfWork broken = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
        DispatchCommandUseCase failing = new DispatchCommandUseCase(
                new FixedAgentStore(agent()), new FixedGateway(), neverWritten, broken, gaps);

        CommandResult result =
                failing.dispatch(operator(), HOME, AGENT, command("c-gap", List.of("echo", "already ran")), NOW);

        assertEquals(7, result.exitCode(), "the command ran; hiding its outcome does not undo that");
        assertNull(neverWritten.last, "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    /** A root-less command: no directory was named, which is the shape a saved script sends. */
    private static CommandExecutionSpec command(String commandId, List<String> argv) {
        return new CommandExecutionSpec(commandId, argv, null, null, 60_000, Map.of(), List.of(), null);
    }

    private static Principal operator() {
        return new Principal("operator-1", HOME, Set.of(Role.OPERATOR));
    }

    private static AgentRecord agent() {
        return new AgentRecord(AGENT, HOME, "edge-1", "00", "1.0", NOW, NOW, null);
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
            throw new UnsupportedOperationException("dispatching does not advertise");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("dispatching does not advertise");
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class FixedGateway implements CommandGateway {

        private int calls;

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            calls++;
            return new CommandResult(
                    spec.commandId(),
                    7,
                    CommandResult.EMPTY_SHA256,
                    123,
                    CommandResult.EMPTY_SHA256,
                    4,
                    true,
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

        private AuditEvent last;

        @Override
        public void append(AuditEvent event) {
            last = event;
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

    private static final class DirectUnitOfWork implements UnitOfWork {

        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }
}
