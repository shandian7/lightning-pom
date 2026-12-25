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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildRunnerUnavailableException;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * The build gateway's own decisions, with the session it speaks through mocked at the frame boundary.
 *
 * <p>The end-to-end retry contract exercises this class against a real control plane; what only this suite can
 * see is the choosing and the routing: which runner is eligible for a git or svn repository, what happens when
 * none or several are live, which frame an open/cancel actually puts on the wire, that a transcript is kept
 * for later polls, and that an unanswered svn poll is called lost instead of hanging.
 */
class WebSocketBuildGatewayTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId RUNNER_ID = new AgentId(UUID.randomUUID());
    private static final AgentRecord RUNNER = new AgentRecord(
            RUNNER_ID,
            TENANT,
            "build-01",
            "00".repeat(32),
            "1.0.0",
            Instant.now(),
            Instant.now(),
            null,
            SubjectKind.RUNNER);

    @Test
    void choosingARunnerNeedsExactlyOneLiveSessionAndTheCapabilityTheRepositoryAsksFor() {
        AgentStore agents = mock(AgentStore.class);
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        WebSocketBuildGateway gateway = new WebSocketBuildGateway(agents, handler);

        when(agents.listRunners(TENANT)).thenReturn(List.of());
        assertThrows(
                BuildRunnerUnavailableException.class,
                () -> gateway.chooseRunner(TENANT, null, RepositoryKind.GIT),
                "no runner is a refusal, not a default");

        when(agents.listRunners(TENANT)).thenReturn(List.of(RUNNER));
        AgentSession live = liveSession(true, false);
        when(handler.sessionFor(RUNNER_ID)).thenReturn(Optional.of(live));
        assertEquals(RUNNER, gateway.chooseRunner(TENANT, null, RepositoryKind.GIT));

        AgentSession second = liveSession(true, false);
        AgentRecord other = new AgentRecord(
                new AgentId(UUID.randomUUID()),
                TENANT,
                "build-02",
                "00".repeat(32),
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null,
                SubjectKind.RUNNER);
        when(agents.listRunners(TENANT)).thenReturn(List.of(RUNNER, other));
        when(handler.sessionFor(other.id())).thenReturn(Optional.of(second));
        BuildRunnerUnavailableException ambiguous = assertThrows(
                BuildRunnerUnavailableException.class, () -> gateway.chooseRunner(TENANT, null, RepositoryKind.GIT));
        assertTrue(ambiguous.getMessage().contains("name the one"), ambiguous.getMessage());

        assertThrows(
                BuildRunnerUnavailableException.class,
                () -> gateway.chooseRunner(
                        TENANT, new AgentId(UUID.randomUUID()).value().toString(), RepositoryKind.GIT),
                "naming a runner that is not enrolled is unknown, not a guess");
    }

    @Test
    void svnChoosingRefusesABuildRunnerWithoutTheSvnCapability() {
        AgentStore agents = mock(AgentStore.class);
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        WebSocketBuildGateway gateway = new WebSocketBuildGateway(agents, handler);

        // supportsBuild but not supportsSvn: a git-only machine cannot answer an svn repository.
        when(agents.listRunners(TENANT)).thenReturn(List.of(RUNNER));
        AgentSession gitOnly = liveSession(true, false);
        when(handler.sessionFor(RUNNER_ID)).thenReturn(Optional.of(gitOnly));
        assertThrows(
                BuildRunnerUnavailableException.class, () -> gateway.chooseRunner(TENANT, null, RepositoryKind.SVN));

        AgentSession withSvn = liveSession(true, true);
        when(handler.sessionFor(RUNNER_ID)).thenReturn(Optional.of(withSvn));
        assertEquals(RUNNER, gateway.chooseRunner(TENANT, null, RepositoryKind.SVN));
    }

    @Test
    void openingABuildPutsTheRequestOnTheWireAndKeepsItsTranscript() throws Exception {
        Recording recording = new Recording();
        WebSocketBuildGateway gateway = recording.gateway();
        String requestId = UUID.randomUUID().toString();
        BuildOpen open = buildOpen(requestId);
        AtomicReference<com.lightningpom.core.build.BuildListener> staged = new AtomicReference<>();

        doAnswer(invocation -> {
                    staged.set(invocation.getArgument(1));
                    return null;
                })
                .when(recording.session)
                .stageBuild(anyString(), any());
        recording.listener = mock(com.lightningpom.core.build.BuildListener.class);
        gateway.open(RUNNER, open, recording.listener);

        ArgumentCaptor<MsgType> types = ArgumentCaptor.forClass(MsgType.class);
        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        org.mockito.Mockito.verify(recording.session).send(types.capture(), bodies.capture());
        assertEquals(MsgType.BUILD_OPEN, types.getValue());
        assertEquals(open, bodies.getValue());

        BuildLogChunk chunk = new BuildLogChunk(requestId, 1, BuildLogStream.STDOUT, "hello\n");
        staged.get().chunk(chunk);
        staged.get().ended(0, null, false, "sha", null, false);

        assertEquals(List.of(chunk), gateway.chunks(requestId, 0, 10), "a poll reads back what was buffered");
        org.mockito.Mockito.verify(recording.listener).chunk(chunk);
        org.mockito.Mockito.verify(recording.listener).ended(0, null, false, "sha", null, false);
    }

    @Test
    void cancellingWithoutALiveSessionIsAnUnreachableRunner() {
        AgentStore agents = mock(AgentStore.class);
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        WebSocketBuildGateway gateway = new WebSocketBuildGateway(agents, handler);
        when(handler.sessionFor(RUNNER_ID)).thenReturn(Optional.empty());

        assertThrows(
                AgentUnreachableException.class,
                () -> gateway.cancel(RUNNER_ID, UUID.randomUUID().toString(), "run", "stage", 1, null, true));
    }

    @Test
    void anAnsweredSvnPollReturnsTheRevisionAndAnUnansweredOneIsCalledLost() {
        Recording recording = new Recording();
        WebSocketBuildGateway gateway = recording.gateway();
        String requestId = UUID.randomUUID().toString();
        SvnInfoRequest request = new SvnInfoRequest(
                requestId,
                "https://svn.example.com/repo",
                "HEAD",
                new BuildAuth("user", "password", null),
                null,
                1_000);

        when(recording.session.stageSvnInfo(anyString()))
                .thenReturn(CompletableFuture.completedFuture(SvnInfoResult.answered(requestId, "42")));
        assertEquals("42", gateway.readSvnRevision(RUNNER, request).revision());

        when(recording.session.stageSvnInfo(anyString())).thenReturn(new CompletableFuture<>());
        AgentUnreachableException lost = assertThrows(
                AgentUnreachableException.class,
                () -> gateway.readSvnRevision(RUNNER, request),
                "a poll the runner never answers must not hang the cron scan");
        assertTrue(lost.getMessage().contains("did not answer svn info in time"), lost.getMessage());
    }

    private static BuildOpen buildOpen(String requestId) {
        return new BuildOpen(
                requestId,
                UUID.randomUUID().toString(),
                1,
                "https://git.example.com/repo.git",
                "HEAD",
                new BuildAuth("user", "password", null),
                "true",
                60_000);
    }

    private static AgentSession liveSession(boolean build, boolean svn) {
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(true);
        when(session.supportsBuild()).thenReturn(build);
        when(session.supportsSvn()).thenReturn(svn);
        return session;
    }

    /** A gateway wired to one live session and a store that lists the single runner. */
    private static Recording recording() {
        return new Recording();
    }

    private static final class Recording {
        private final AgentStore agents = mock(AgentStore.class);
        private final AgentSessionHandler handler = mock(AgentSessionHandler.class);
        private final AgentSession session = liveSession(true, true);
        private com.lightningpom.core.build.BuildListener listener;

        private Recording() {
            when(agents.listRunners(TENANT)).thenReturn(List.of(RUNNER));
            when(handler.sessionFor(RUNNER_ID)).thenReturn(Optional.of(session));
        }

        private WebSocketBuildGateway gateway() {
            return new WebSocketBuildGateway(agents, handler, mock(ApplicationEventPublisher.class));
        }
    }
}
