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
package com.lightningpom.asset.controlplane.docker;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.protocol.DockerExecStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What an exec entry may answer, how large it may grow, and for how long.
 *
 * <p>The registry sits between an agent session's reader thread and an HTTP poll. The two failures that would
 * matter in that position are pinned here: an entry that keeps accepting output after its terminal, and a client
 * that falls behind turning into an unbounded buffer. Both end in one explicit terminal rather than a silent
 * inconsistency.
 */
class DockerExecRegistryTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final AgentId OTHER_AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000e2"));
    private static final String CONTAINER = "c1";
    private static final Instant BASE_INSTANT = Instant.parse("2026-11-13T10:00:00Z");

    @Test
    void chunksAreNumberedFromOneAndAfterIsIncremental() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        registry.attach(id, new Handle(), BASE_INSTANT);

        assertTrue(registry.append(id, DockerExecStream.STDOUT, "one", BASE_INSTANT.plusSeconds(1)));
        assertTrue(registry.append(id, DockerExecStream.STDERR, "two", BASE_INSTANT.plusSeconds(2)));

        DockerExecRegistry.ExecView all = registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plusSeconds(3))
                .orElseThrow();
        assertEquals(
                List.of(1L, 2L),
                all.chunks().stream().map(DockerExecRegistry.Chunk::seq).toList());
        assertEquals(DockerExecStream.STDOUT, all.chunks().getFirst().stream());
        assertEquals("two", all.chunks().get(1).text());

        DockerExecRegistry.ExecView afterFirst = registry.view(
                        TENANT, AGENT, CONTAINER, id, 1, BASE_INSTANT.plusSeconds(4))
                .orElseThrow();
        assertEquals(1, afterFirst.chunks().size());
        assertEquals(2, afterFirst.chunks().getFirst().seq());

        DockerExecRegistry.ExecView afterAll = registry.view(
                        TENANT, AGENT, CONTAINER, id, 2, BASE_INSTANT.plusSeconds(5))
                .orElseThrow();
        assertTrue(afterAll.chunks().isEmpty());
        assertTrue(afterAll.running());
    }

    @Test
    void theChunkBoundEndsTheSessionWithSlowConsumerAndClosesTheHandle() {
        DockerExecRegistry registry = new DockerExecRegistry(2, 1_024);
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        Handle handle = new Handle();
        registry.attach(id, handle, BASE_INSTANT);

        assertTrue(registry.append(id, DockerExecStream.STDOUT, "one", BASE_INSTANT.plusSeconds(1)));
        assertTrue(registry.append(id, DockerExecStream.STDOUT, "two", BASE_INSTANT.plusSeconds(2)));
        assertFalse(
                registry.append(id, DockerExecStream.STDOUT, "three", BASE_INSTANT.plusSeconds(3)),
                "the chunk that would cross the bound must not be accepted");

        DockerExecRegistry.ExecView view = registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plusSeconds(4))
                .orElseThrow();
        assertEquals(2, view.chunks().size(), "the chunks that fit stay readable");
        assertEquals(DockerExecRegistry.SLOW_CONSUMER, view.failed());
        assertFalse(view.running());
        await().atMost(Duration.ofSeconds(5)).until(() -> handle.closedCount == 1);
        assertFalse(
                registry.append(id, DockerExecStream.STDOUT, "four", BASE_INSTANT.plusSeconds(5)),
                "a terminal session accepts no more output");
    }

    @Test
    void theByteBoundIsTheSecondCeiling() {
        DockerExecRegistry registry = new DockerExecRegistry(100, 4);
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        registry.attach(id, new Handle(), BASE_INSTANT);

        assertTrue(registry.append(id, DockerExecStream.STDOUT, "abc", BASE_INSTANT.plusSeconds(1)));
        assertFalse(
                registry.append(id, DockerExecStream.STDOUT, "de", BASE_INSTANT.plusSeconds(2)),
                "3 + 2 bytes crosses a 4-byte ceiling");

        DockerExecRegistry.ExecView view = registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plusSeconds(3))
                .orElseThrow();
        assertEquals(1, view.chunks().size());
        assertEquals(DockerExecRegistry.SLOW_CONSUMER, view.failed());
    }

    @Test
    void aTerminalIsKeptForAnHourAndThenPruned() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        registry.attach(id, new Handle(), BASE_INSTANT);
        assertTrue(registry.exit(id, 7, BASE_INSTANT.plusSeconds(30)));

        assertTrue(registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plus(Duration.ofMinutes(30)))
                .isPresent());
        assertTrue(
                registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plus(Duration.ofHours(2)))
                        .isEmpty(),
                "a terminal entry is a read for an hour, not forever");
    }

    @Test
    void aRunningSessionIsNotPrunedByAgeBecauseSilenceIsOrdinary() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);

        assertTrue(registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plus(Duration.ofHours(10)))
                .isPresent());
    }

    @Test
    void theFirstTerminalEndsTheSessionAndLaterEventsAreDropped() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        registry.attach(id, new Handle(), BASE_INSTANT);

        assertTrue(registry.exit(id, 7, BASE_INSTANT.plusSeconds(1)));
        assertFalse(registry.exit(id, 8, BASE_INSTANT.plusSeconds(2)), "an exit is the one terminal");
        assertFalse(registry.fail(id, "ENGINE_UNAVAILABLE", BASE_INSTANT.plusSeconds(3)));
        assertFalse(registry.append(id, DockerExecStream.STDOUT, "late", BASE_INSTANT.plusSeconds(4)));

        DockerExecRegistry.ExecView view = registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plusSeconds(5))
                .orElseThrow();
        assertEquals(7, view.exitCode());
        assertNull(view.failed());
        assertTrue(view.chunks().isEmpty());
    }

    @Test
    void aHandleAttachedAfterTheTerminalIsClosedInsteadOfKept() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        assertTrue(registry.exit(id, 0, BASE_INSTANT.plusSeconds(1)));

        Handle late = new Handle();
        registry.attach(id, late, BASE_INSTANT.plusSeconds(2));

        assertEquals(1, late.closedCount, "a session nobody can end must not hold a live handle");
    }

    @Test
    void cancelClosesTheHandleAndAnswersCancelledImmediately() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        Handle handle = new Handle();
        registry.attach(id, handle, BASE_INSTANT);

        assertTrue(registry.cancel(TENANT, AGENT, CONTAINER, id, BASE_INSTANT.plusSeconds(1)));
        // The close is asynchronous on purpose - this thread is the HTTP request's, and a transport close
        // can wait on a socket - so the test waits for it instead of assuming it has landed.
        await().atMost(Duration.ofSeconds(5)).until(() -> handle.closedCount == 1);
        DockerExecRegistry.ExecView view = registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT.plusSeconds(2))
                .orElseThrow();
        assertEquals(DockerExecRegistry.CANCELLED, view.failed());
        assertFalse(view.running());

        assertTrue(
                registry.cancel(TENANT, AGENT, CONTAINER, id, BASE_INSTANT.plusSeconds(3)), "cancel stays idempotent");
        assertEquals(1, handle.closedCount, "a second cancel does not close an already finished handle");
    }

    @Test
    void anotherTenantAgentOrContainerCannotSeeTheSession() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);

        assertTrue(registry.view(
                        TenantId.parse("11111111-1111-1111-1111-111111111111"), AGENT, CONTAINER, id, 0, BASE_INSTANT)
                .isEmpty());
        assertTrue(registry.view(TENANT, OTHER_AGENT, CONTAINER, id, 0, BASE_INSTANT)
                .isEmpty());
        assertTrue(registry.view(TENANT, AGENT, "another-container", id, 0, BASE_INSTANT)
                .isEmpty());
        assertFalse(registry.input(TENANT, OTHER_AGENT, CONTAINER, id, "x"));
        assertFalse(registry.closeInput(TENANT, AGENT, "another-container", id));
        assertFalse(registry.cancel(TENANT, OTHER_AGENT, CONTAINER, id, BASE_INSTANT));
    }

    @Test
    void inputAndCloseInputReachALiveHandleAndAreDroppedAfterTheTerminal() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        Handle handle = new Handle();
        registry.attach(id, handle, BASE_INSTANT);

        assertTrue(registry.input(TENANT, AGENT, CONTAINER, id, "echo hi\n"));
        assertTrue(registry.closeInput(TENANT, AGENT, CONTAINER, id));
        assertEquals(List.of("echo hi\n"), handle.inputs);
        assertTrue(handle.inputClosed);

        registry.exit(id, 0, BASE_INSTANT.plusSeconds(1));
        assertTrue(
                registry.input(TENANT, AGENT, CONTAINER, id, "after"),
                "an ended session drops input rather than refusing it");
        assertTrue(registry.closeInput(TENANT, AGENT, CONTAINER, id));
        assertEquals(List.of("echo hi\n"), handle.inputs);
    }

    @Test
    void removeForgetsTheEntryAndClosesItsHandle() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        Handle handle = new Handle();
        registry.attach(id, handle, BASE_INSTANT);

        registry.remove(id);

        assertTrue(registry.view(TENANT, AGENT, CONTAINER, id, 0, BASE_INSTANT).isEmpty());
        assertEquals(1, handle.closedCount);
        assertFalse(registry.input(TENANT, AGENT, CONTAINER, id, "x"));
    }

    /** A handle with counters; the registry only ever calls these four methods. */
    /**
     * The registry's ceilings are two-layered on purpose: a global cap alone would let one tenant open
     * every slot and answer every other tenant's exec busy - an outage bought with one account. The
     * fifty-first session of one tenant is refused with the capacity exception the handler answers as 429,
     * the next tenant's first still lands, and the global cap answers the same way when the whole map is
     * full.
     */
    @Test
    void aTenantCannotFillTheWholeRegistryAndTheGlobalCapStillHolds() {
        final DockerExecRegistry registry = new DockerExecRegistry();
        for (int i = 0; i < DockerExecRegistry.MAX_RUNNING_SESSIONS_PER_TENANT; i++) {
            registry.create(TENANT, AGENT, "c-" + i, BASE_INSTANT);
        }
        assertThrows(
                DockerExecCapacityException.class,
                () -> registry.create(TENANT, AGENT, "c-over", BASE_INSTANT),
                "the per-tenant ceiling is what stops one account from taking every slot");
        // Another tenant's first slot still lands: the ceiling answers the taker, not the machine.
        registry.create(new TenantId(UUID.randomUUID()), OTHER_AGENT, "c-other", BASE_INSTANT);

        final DockerExecRegistry full = new DockerExecRegistry();
        final TenantId filler = new TenantId(UUID.randomUUID());
        for (int i = 0; i < DockerExecRegistry.MAX_RUNNING_SESSIONS; i++) {
            // Walk the global cap across tenants so the per-tenant ceiling is never the one that fires.
            full.create(i % 10 == 0 ? filler : new TenantId(UUID.randomUUID()), AGENT, "c-" + i, BASE_INSTANT);
        }
        assertThrows(
                DockerExecCapacityException.class,
                () -> full.create(filler, AGENT, "c-over", BASE_INSTANT),
                "the global ceiling answers the same refusal once every slot is taken");
    }

    /**
     * A running session whose client stopped polling (or vanished without cancelling) must not hold the
     * agent's one exec slot forever: past the idle limit the registry ends it with {@code IDLE_CLOSED}
     * and releases the handle on its own, so the slot comes back without anyone naming the session.
     */
    @Test
    void anIdleRunningSessionIsEndedAndItsHandleReleased() {
        DockerExecRegistry registry = new DockerExecRegistry();
        UUID id = registry.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        Handle handle = new Handle();
        registry.attach(id, handle, BASE_INSTANT.plusMillis(1));
        registry.append(id, DockerExecStream.STDOUT, "one", BASE_INSTANT.plusSeconds(1));

        registry.view(
                TENANT,
                AGENT,
                CONTAINER,
                id,
                0,
                BASE_INSTANT.plus(Duration.ofHours(24)).plusSeconds(2));
        await().atMost(Duration.ofSeconds(5)).until(() -> handle.closedCount == 1);

        DockerExecRegistry.ExecView view = registry.view(
                        TENANT,
                        AGENT,
                        CONTAINER,
                        id,
                        0,
                        BASE_INSTANT.plus(Duration.ofHours(24)).plusSeconds(2))
                .orElseThrow();
        assertFalse(view.running(), "the idler is terminal, so its slot is back");
        assertEquals(DockerExecRegistry.IDLE_CLOSED, view.failed());

        // A session that was polled again before the limit never sees this end: the limit reads the
        // session's own last activity, not the wall clock of this prune.
        DockerExecRegistry fresh = new DockerExecRegistry();
        UUID lively = fresh.create(TENANT, AGENT, CONTAINER, BASE_INSTANT);
        fresh.attach(lively, new Handle(), BASE_INSTANT.plusMillis(1));
        fresh.append(
                lively,
                DockerExecStream.STDOUT,
                "two",
                BASE_INSTANT.plus(Duration.ofHours(23)).plus(Duration.ofMinutes(59)));
        fresh.view(
                TENANT,
                AGENT,
                CONTAINER,
                lively,
                0,
                BASE_INSTANT.plus(Duration.ofHours(24)).plus(Duration.ofMinutes(1)));
        assertTrue(
                fresh.view(
                                TENANT,
                                AGENT,
                                CONTAINER,
                                lively,
                                0,
                                BASE_INSTANT.plus(Duration.ofHours(24)).plus(Duration.ofMinutes(1)))
                        .orElseThrow()
                        .running(),
                "activity inside the limit keeps the session alive");
    }

    private static final class Handle extends DockerExec {

        private final List<String> inputs = new ArrayList<>();
        private boolean inputClosed;
        private volatile int closedCount;

        @Override
        public void input(String text) {
            inputs.add(text);
        }

        @Override
        public void closeInput() {
            inputClosed = true;
        }

        @Override
        public void close() {
            closedCount++;
        }
    }
}
