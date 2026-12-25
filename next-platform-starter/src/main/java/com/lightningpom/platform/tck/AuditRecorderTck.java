package com.lightningpom.platform.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link AuditRecorder} implementation has to pass. The chain is the platform's
 * tamper-evident memory, so what the two deliveries must agree on is the sequence allocation (contiguous,
 * per tenant, starting at one), the two walk directions, and that one tenant can never read another's chain.
 *
 * <p>The actions used here are real vocabulary entries: the schema refuses an action outside the registered
 * set, so a suite that invented its own would test a row the platform never writes.
 */
public abstract class AuditRecorderTck {

    protected static final Instant BASE_INSTANT = Instant.parse("2026-11-20T00:00:00Z");
    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final TenantId OTHER = new TenantId(UUID.randomUUID());

    protected abstract AuditRecorder freshStore();

    private static AuditEvent event(TenantId tenant, String action, Instant at) {
        return AuditEvent.of(tenant, "actor", action, "agent/x", "detail", at);
    }

    @Test
    void appendAllocatesAContiguousPerTenantSequenceStartingAtOne() {
        AuditRecorder store = freshStore();
        store.append(event(TENANT, "agent.register", BASE_INSTANT));
        store.append(event(TENANT, "agent.revoke", BASE_INSTANT.plusSeconds(1)));
        store.append(event(TENANT, "command.batch.dispatch", BASE_INSTANT.plusSeconds(2)));

        List<AuditChainEntry> chain = store.chainAfter(TENANT, 0, 10);
        assertEquals(
                List.of(1L, 2L, 3L), chain.stream().map(AuditChainEntry::seq).toList());
        assertEquals("agent.register", chain.getFirst().event().action());
        assertEquals("command.batch.dispatch", chain.get(2).event().action());
    }

    @Test
    void chainBeforeReadsTheTailNewestFirst() {
        AuditRecorder store = freshStore();
        store.append(event(TENANT, "agent.register", BASE_INSTANT));
        store.append(event(TENANT, "agent.revoke", BASE_INSTANT.plusSeconds(1)));
        store.append(event(TENANT, "command.batch.dispatch", BASE_INSTANT.plusSeconds(2)));

        List<AuditChainEntry> tail = store.chainBefore(TENANT, Long.MAX_VALUE, 10);
        assertEquals(
                List.of(3L, 2L, 1L), tail.stream().map(AuditChainEntry::seq).toList());
    }

    @Test
    void chainAfterHonoursTheAfterCursorAndTheLimit() {
        AuditRecorder store = freshStore();
        String[] actions = {
            "agent.register", "agent.revoke", "command.batch.dispatch", "command.batch.cancel", "script.trigger"
        };
        for (int i = 0; i < actions.length; i++) {
            store.append(event(TENANT, actions[i], BASE_INSTANT.plusSeconds(i + 1)));
        }
        List<AuditChainEntry> page = store.chainAfter(TENANT, 2, 2);
        assertEquals(List.of(3L, 4L), page.stream().map(AuditChainEntry::seq).toList());
    }

    @Test
    void oneTenantsChainIsInvisibleToAnotherAndSequencesAreIndependent() {
        AuditRecorder store = freshStore();
        store.append(event(TENANT, "agent.register", BASE_INSTANT));
        store.append(event(TENANT, "agent.revoke", BASE_INSTANT.plusSeconds(1)));
        store.append(event(OTHER, "command.batch.dispatch", BASE_INSTANT.plusSeconds(2)));

        List<AuditChainEntry> mine = store.chainAfter(TENANT, 0, 10);
        assertEquals(2, mine.size());
        assertTrue(mine.stream().allMatch(e -> e.event().tenant().equals(TENANT)));
        // The other tenant's chain starts at one of its own, not continuing this tenant's sequence.
        assertEquals(
                List.of(1L),
                store.chainAfter(OTHER, 0, 10).stream()
                        .map(AuditChainEntry::seq)
                        .toList());
    }

    @Test
    void theEntryCarriesTheEventAndALinkToItsPredecessor() {
        AuditRecorder store = freshStore();
        store.append(event(TENANT, "agent.register", BASE_INSTANT));
        store.append(event(TENANT, "agent.revoke", BASE_INSTANT.plusSeconds(1)));

        List<AuditChainEntry> chain = store.chainAfter(TENANT, 0, 10);
        AuditChainEntry second = chain.get(1);
        assertEquals("agent.revoke", second.event().action());
        assertEquals("agent/x", second.event().target());
        assertEquals(chain.getFirst().hash(), second.prevHash(), "the second link names the first hash");
    }
}
