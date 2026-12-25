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
package com.lightningpom.gateway.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.session.FrameCodec;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

/**
 * The consumer of the heartbeat's running-command list: what it takes for the platform to stop waiting for a
 * result that is not coming.
 *
 * <p>Absence from one report is produced by two ordinary races - a dispatch still on the wire when the agent
 * snapshotted, and a result already handed to the transport but not yet decoded here - so each claim below is
 * one direction of the rule that keeps those races from being reported as a lost outcome. They are separate
 * methods because "gave up too early" and "never gave up" are different defects.
 *
 * <p>The transport is a mock because nothing in this class sends: reconciliation only reads a list and wakes
 * whoever parked a dispatch. The real wire path is driven by the contract suite.
 */
class AgentSessionReconcileTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void twoIdleReportsGiveUpOnTheCommandAndSayTheResultIsLost() {
        AgentSession session = reporting();
        CompletableFuture<CommandResult> answer = session.stage("c-1");

        assertEquals(List.of(), session.reconcile(List.of()));
        assertEquals(List.of("c-1"), session.reconcile(List.of()));

        ExecutionException failure = assertThrows(ExecutionException.class, () -> answer.get(10, TimeUnit.SECONDS));
        assertInstanceOf(
                CommandResultLostException.class,
                failure.getCause(),
                "a lost result must not arrive as a timeout: the machine answered about its own work");
        assertFalse(
                session.isDriving("c-1"),
                "the id is still registered, so a later abort would claim this instance can reach it");
    }

    @Test
    void oneIdleReportLeavesTheDispatchParked() {
        AgentSession session = reporting();
        CompletableFuture<CommandResult> answer = session.stage("c-1");

        assertEquals(List.of(), session.reconcile(List.of()));

        assertFalse(
                answer.isDone(),
                "one report can be a snapshot taken before the dispatch arrived; giving up here would kill a"
                        + " command that is about to start");
        assertTrue(session.isDriving("c-1"));
    }

    @Test
    void aReportNamingTheCommandClearsTheEarlierAbsence() {
        AgentSession session = reporting();
        CompletableFuture<CommandResult> answer = session.stage("c-1");

        session.reconcile(List.of());
        assertEquals(List.of(), session.reconcile(List.of("c-1")));
        assertEquals(List.of(), session.reconcile(List.of()));

        assertFalse(
                answer.isDone(),
                "two absences with a sighting between them are not two in a row, so the count must reset"
                        + " rather than accumulate");
    }

    @Test
    void anAgentThatNeverAdvertisedTheReportIsLeftOnItsDeadline() {
        AgentSession session = session(List.of("exec", "heartbeat"));
        CompletableFuture<CommandResult> answer = session.stage("c-1");

        for (int beat = 0; beat < 5; beat++) {
            assertEquals(List.of(), session.reconcile(List.of()));
        }

        assertFalse(
                answer.isDone(),
                "an agent that predates the field reports an empty list every time, so reconciling against it"
                        + " would call every command lost");
    }

    @Test
    void aResultThatArrivedIsNotLaterCalledLost() {
        AgentSession session = reporting();
        CompletableFuture<CommandResult> answer = session.stage("c-1");
        CommandResult real = new CommandResult(
                "c-1", 0, CommandResult.EMPTY_SHA256, 12, CommandResult.EMPTY_SHA256, 0, false, false, false);
        session.deliver(real);

        assertEquals(List.of(), session.reconcile(List.of()));
        assertEquals(List.of(), session.reconcile(List.of()));

        assertEquals(real, answer.getNow(null), "the real outcome must survive reports about a finished command");
    }

    /**
     * The other way a result stops coming: the transport itself dies. Then waiting is over at once - every
     * parked dispatch fails with the unreachable answer rather than hanging until some deadline, and none of
     * their ids stays registered as drivable.
     */
    @Test
    void losingTheTransportFailsEveryParkedDispatchAtOnce() {
        AgentSession session = reporting();
        CompletableFuture<CommandResult> first = session.stage("c-1");
        CompletableFuture<CommandResult> second = session.stage("c-2");

        session.abandonCommands();

        ExecutionException lost = assertThrows(ExecutionException.class, () -> first.get(10, TimeUnit.SECONDS));
        assertInstanceOf(AgentUnreachableException.class, lost.getCause());
        assertTrue(second.isCompletedExceptionally(), "the whole batch goes, not only the first parked one");
        assertFalse(session.isDriving("c-1"));
        assertFalse(session.isDriving("c-2"));
    }

    private static AgentSession reporting() {
        return session(List.of("exec", "heartbeat", "running-commands"));
    }

    private static AgentSession session(List<String> capabilities) {
        Instant now = Instant.now();
        AgentRecord agent = new AgentRecord(
                AgentId.random(), TenantId.STANDALONE, "reconcile-test", "key", "1.0.0", now, now, null);
        AgentSession session = new AgentSession(CODEC, "session-reconcile", agent, mock(WebSocketSession.class));
        session.advertise(capabilities);
        session.markAuthenticated();
        return session;
    }
}
