package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The shared lookup every machine-facing entry point uses, checked where its two promises live: the refusal is the
 * same type and the same words as the eight copies it replaced, and the one caller that must read a revoked row
 * (revocation itself) still can.
 */
class AgentScopeTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");

    private final AgentId id = AgentId.random();
    private final Agents agents = new Agents();

    @Test
    void anActiveAgentIsReturnedAsTheStoreHasIt() {
        AgentRecord active = agents.add(id, "web-01", null);

        assertSame(active, AgentScope.requireActive(agents, TENANT, id));
    }

    /**
     * The third refusal, for the row V48 made possible: a runner is a real machine with a real session, so the
     * reachability refusals do not apply, and the lookup returns it - which is what revocation needs. But every
     * dispatch, file, terminal and Docker request through {@code requireActive} must stop here with a reason,
     * not travel to the session whose frame guard would answer NOT_SUPPORTED on the wire.
     */
    @Test
    void aRunnerRowIsReturnedByTheLookupButRefusedByRequireActive() {
        AgentRecord runner =
                new AgentRecord(id, TENANT, "build-01", "key-of-build-01", "1.0.0", NOW, NOW, null, SubjectKind.RUNNER);
        agents.save(runner);

        assertSame(runner, AgentScope.lookup(agents, TENANT, id), "the bookkeeping still reads the row");

        AgentNotDispatchableException refused =
                assertThrows(AgentNotDispatchableException.class, () -> AgentScope.requireActive(agents, TENANT, id));
        assertEquals(
                "agent build-01 is a runner runner, not a dispatchable machine",
                refused.getMessage(),
                "the answer names what the row is, not a protocol code");
    }

    /**
     * The first half of the pair: an id this tenant does not hold. The message is the one eight use cases used to
     * spell by hand, and sessions and clients match on it, so it is pinned literally.
     */
    @Test
    void anUnknownIdIsRefusedWithTheSameWordsEveryEntryPointUsed() {
        AgentUnreachableException unknown =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.requireActive(agents, TENANT, id));

        assertEquals("no agent " + id + " for this tenant", unknown.getMessage());
    }

    /**
     * The second half: a revoked row. Revocation is a tombstone, not a deletion, so the id still resolves in the
     * store - the refusal has to come from the lookup, not from a missing row.
     */
    @Test
    void aRevokedAgentIsRefusedWithTheSameWordsEveryEntryPointUsed() {
        agents.add(id, "web-revoked", NOW);

        AgentUnreachableException revoked =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.requireActive(agents, TENANT, id));

        assertEquals("agent web-revoked is revoked", revoked.getMessage());
    }

    /**
     * The exception: revocation must read the row it is about to tombstone, including one that is already revoked,
     * or its audit line cannot say {@code alreadyRevoked=true}.
     */
    @Test
    void theLookupItselfDoesNotRefuseARevokedRow() {
        AgentRecord revoked = agents.add(id, "web-revoked", NOW);

        assertTrue(AgentScope.lookup(agents, TENANT, id).isRevoked());
        assertEquals(revoked, AgentScope.lookup(agents, TENANT, id));
    }

    @Test
    void theLookupStillRefusesAnUnknownIdWithTheSameMessage() {
        AgentUnreachableException unknown =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.lookup(agents, TENANT, id));

        assertEquals("no agent " + id + " for this tenant", unknown.getMessage());
    }

    /**
     * A witness through the real use case: revoking an agent that is already revoked is not refused, the row is
     * read (so {@code alreadyRevoked} is true) and the session is torn down again. If the lookup refused revoked
     * rows this fails before anything is recorded.
     */
    @Test
    void revokingAnAlreadyRevokedAgentRecordsWhatItFoundAndStillClosesTheSession() {
        agents.add(id, "web-gone", NOW.minusSeconds(60));
        RecordingGateway gateway = new RecordingGateway();
        RecordingAudit audit = new RecordingAudit();
        RevokeAgentUseCase revoke = new RevokeAgentUseCase(agents, gateway, audit, new DirectUnitOfWork());

        revoke.revoke(owner(), TENANT, id, NOW);

        assertEquals(1, gateway.disconnected.size());
        assertEquals(1, audit.appended.size());
        assertTrue(
                audit.appended.getFirst().detail().contains("alreadyRevoked=true"),
                audit.appended.getFirst().detail());
    }

    private Principal owner() {
        return new Principal("alice", TENANT, Set.of(Role.OWNER));
    }

    private static final class Agents implements AgentStore {

        private final List<AgentRecord> rows = new ArrayList<>();

        AgentRecord add(AgentId id, String name, Instant revokedAt) {
            AgentRecord record = new AgentRecord(id, TENANT, name, "key-of-" + name, "1.0.0", NOW, NOW, revokedAt);
            rows.add(record);
            return record;
        }

        @Override
        public void save(AgentRecord agent) {
            rows.add(agent);
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return rows.stream()
                    .filter(a -> a.tenant().equals(tenant) && a.id().equals(id))
                    .findFirst();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return rows.stream()
                    .filter(a -> a.tenant().equals(tenant) && a.name().equals(name))
                    .findFirst();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return rows.stream().filter(a -> a.tenant().equals(tenant)).toList();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            // Not this test's subject.
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            // The real store writes the tombstone; the fake keeps the row the test handed in.
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            // Not this test's subject.
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return rows.stream().filter(a -> a.publicKey().equals(publicKeyHex)).findFirst();
        }
    }

    private static final class RecordingGateway implements CommandGateway {

        private final List<AgentId> disconnected = new ArrayList<>();

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            throw new UnsupportedOperationException("revocation does not dispatch");
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException("revocation does not abort");
        }

        @Override
        public void disconnect(AgentId agent, String reason) {
            disconnected.add(agent);
        }
    }

    private static final class RecordingAudit implements AuditRecorder {

        private final List<AuditEvent> appended = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            appended.add(event);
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
