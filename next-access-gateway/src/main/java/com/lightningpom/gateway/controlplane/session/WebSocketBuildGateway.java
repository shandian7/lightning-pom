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

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.BuildRunnerUnavailableException;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Asks a runner that already holds a session; the control plane never dials a builder.
 *
 * <p>The runner is chosen here, not by the caller's URL: a request may name one, and without a name exactly
 * one connected runner advertising {@code build} is used. Zero, several, or a named one that is not a live
 * runner of this tenant is a 409 - the platform does not guess where an operator's build should run.
 *
 * <p>Chunks are buffered per run so a poll can read them after the frame that carried them is gone. The buffer
 * is bounded twice: by characters per run (a runaway build cannot grow the heap) and by the number of runs
 * kept (a busy tenant's old transcripts are evicted oldest-first). Eviction loses history, not the run row -
 * the row is the tenant's record, the transcript is a convenience view, and the control plane says so.
 *
 * <p>The gateway never writes the audit chain: starting and cancelling are the use cases' events, and reading
 * a transcript is not an event somebody caused.
 */
public class WebSocketBuildGateway implements BuildGateway {

    /** Two million characters per run is about four mebibytes of UTF-16, the same order as one log budget. */
    static final int MAX_TRANSCRIPT_CHARS = 2_000_000;

    /** Two hundred transcripts is more than an operator can read in a session; older ones are evicted. */
    static final int MAX_TRANSCRIPTS = 200;

    /** The socket gets this much longer than the runner's own client deadline before the poll is called lost. */
    static final long POLL_GRACE_MILLIS = 5_000;

    private final AgentStore agents;
    private final AgentSessionHandler handler;
    private final ApplicationEventPublisher events;

    /** Access-ordered so a polled run stays; eviction takes the least recently touched transcript. */
    private final Map<String, Transcript> transcripts = new BoundedAccessMap<>(MAX_TRANSCRIPTS);

    private static final class BoundedAccessMap<V> extends LinkedHashMap<String, V> {
        private static final long serialVersionUID = 1L;
        private final int maxEntries;

        BoundedAccessMap(int maxEntries) {
            super(16, 0.75f, true);
            this.maxEntries = maxEntries;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
            return size() > maxEntries;
        }
    }

    public WebSocketBuildGateway(AgentStore agents, AgentSessionHandler handler) {
        this(agents, handler, null);
    }

    public WebSocketBuildGateway(AgentStore agents, AgentSessionHandler handler, ApplicationEventPublisher events) {
        this.agents = agents;
        this.handler = handler;
        this.events = events;
    }

    @Override
    public AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind) {
        RepositoryKind repositoryKind = kind == null ? RepositoryKind.GIT : kind;
        boolean svn = repositoryKind == RepositoryKind.SVN;
        List<AgentRecord> runners = agents.listRunners(tenant).stream()
                .filter(candidate -> !candidate.isRevoked())
                .toList();
        if (requestedRunnerId != null && !requestedRunnerId.isBlank()) {
            AgentId id;
            try {
                id = AgentId.parse(requestedRunnerId);
            } catch (RuntimeException _) {
                throw new BuildRunnerUnavailableException(
                        BuildRunnerUnavailableException.Reason.UNKNOWN,
                        "no runner " + requestedRunnerId + " in this tenant");
            }
            AgentRecord named = runners.stream()
                    .filter(candidate -> candidate.id().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new BuildRunnerUnavailableException(
                            BuildRunnerUnavailableException.Reason.UNKNOWN,
                            "no runner " + requestedRunnerId + " in this tenant"));
            if (liveBuildRunner(named, repositoryKind).isEmpty()) {
                throw new BuildRunnerUnavailableException(
                        BuildRunnerUnavailableException.Reason.OFFLINE,
                        "runner " + named.name() + " holds no live " + (svn ? "build.svn" : "build") + " session");
            }
            return named;
        }
        List<AgentRecord> connected = runners.stream()
                .filter(candidate -> liveBuildRunner(candidate, repositoryKind).isPresent())
                .toList();
        if (connected.isEmpty()) {
            throw new BuildRunnerUnavailableException(
                    BuildRunnerUnavailableException.Reason.NO_RUNNER,
                    "no runner is connected and advertising " + (svn ? "build.svn" : "build"));
        }
        if (connected.size() > 1) {
            throw new BuildRunnerUnavailableException(
                    BuildRunnerUnavailableException.Reason.AMBIGUOUS,
                    connected.size() + " runners are connected; name the one this build should use");
        }
        return connected.getFirst();
    }

    @Override
    public void open(AgentRecord runner, BuildOpen request, BuildListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(runner);
        Transcript transcript = transcript(request.requestId());
        session.stageBuild(request.requestId(), new Routing(listener, transcript, request.requestId(), events));
        try {
            session.send(MsgType.BUILD_OPEN, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonBuild(request.requestId());
            throw new AgentUnreachableException("runner " + runner.name() + " closed mid-request", e);
        }
    }

    @Override
    public void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(runner);
        Transcript transcript = transcript(request.requestId());
        session.stageBuild(request.requestId(), new Routing(listener, transcript, request.requestId(), events));
        try {
            session.send(MsgType.DOCKER_BUILD_OPEN, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonBuild(request.requestId());
            throw new AgentUnreachableException("runner " + runner.name() + " closed mid-request", e);
        }
    }

    @Override
    public void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(runner, RepositoryKind.SVN);
        Transcript transcript = transcript(request.requestId());
        session.stageBuild(request.requestId(), new Routing(listener, transcript, request.requestId(), events));
        try {
            session.send(MsgType.SVN_BUILD_OPEN, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonBuild(request.requestId());
            throw new AgentUnreachableException("runner " + runner.name() + " closed mid-request", e);
        }
    }

    /**
     * The poll's request/answer pair. The wait is bounded by the request's own deadline plus a margin:
     * the runner's own client deadline is the shorter one, so a slow repository answers with its platform reason
     * before this caller gives up on the socket.
     */
    @Override
    public SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request) {
        Objects.requireNonNull(request, "request");
        AgentSession session = live(runner, RepositoryKind.SVN);
        CompletableFuture<SvnInfoResult> answer = session.stageSvnInfo(request.requestId());
        try {
            session.send(MsgType.SVN_INFO_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonSvnInfo(request.requestId());
            throw new AgentUnreachableException("runner " + runner.name() + " closed mid-poll", e);
        }
        try {
            return answer.get(request.timeoutMillis() + POLL_GRACE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonSvnInfo(request.requestId());
            throw new AgentUnreachableException("runner " + runner.name() + " did not answer svn info in time", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            session.abandonSvnInfo(request.requestId());
            throw new AgentUnreachableException("interrupted while waiting for svn info", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof AgentUnreachableException gone) {
                throw gone;
            }
            throw new AgentUnreachableException("runner " + runner.name() + " failed the svn poll", e.getCause());
        }
    }

    @Override
    public void cancel(
            AgentId runnerId,
            String requestId,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        AgentSession session = handler.sessionFor(runnerId)
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsBuild)
                .orElseThrow(
                        () -> new AgentUnreachableException("runner " + runnerId + " holds no live build session"));
        try {
            session.send(
                    MsgType.BUILD_CANCEL,
                    new BuildCancel(requestId, runId, stageRunId, attempt, ackToken, ackRequired));
        } catch (UncheckedIOException | IllegalStateException e) {
            throw new AgentUnreachableException("runner " + runnerId + " closed mid-request", e);
        }
    }

    @Override
    public List<BuildLogChunk> chunks(String requestId, long after, int limit) {
        Transcript transcript;
        synchronized (transcripts) {
            transcript = transcripts.get(requestId);
        }
        return transcript == null ? List.of() : transcript.after(after, limit);
    }

    private Optional<AgentSession> liveBuildRunner(AgentRecord runner, RepositoryKind kind) {
        return handler.sessionFor(runner.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsBuild)
                .filter(session -> kind != RepositoryKind.SVN || session.supportsSvn());
    }

    private AgentSession live(AgentRecord runner) {
        return live(runner, RepositoryKind.GIT);
    }

    private AgentSession live(AgentRecord runner, RepositoryKind kind) {
        return liveBuildRunner(runner, kind)
                .orElseThrow(() -> new AgentUnreachableException("runner " + runner.name() + " holds no live "
                        + (kind == RepositoryKind.SVN ? "build.svn" : "build") + " session"));
    }

    private Transcript transcript(String requestId) {
        synchronized (transcripts) {
            return transcripts.computeIfAbsent(requestId, _ -> new Transcript());
        }
    }

    /** Buffers the chunk and hands it to the caller's listener; the listener's terminal still arrives once. */
    private record Routing(
            BuildListener listener, Transcript transcript, String buildRunId, ApplicationEventPublisher events)
            implements BuildListener {

        @Override
        public void chunk(BuildLogChunk chunk) {
            transcript.add(chunk);
            listener.chunk(chunk);
        }

        @Override
        public void ended(
                Integer exitCode,
                String failed,
                boolean logTruncated,
                String commitSha,
                String sourceRevision,
                boolean skipped) {
            try {
                listener.ended(exitCode, failed, logTruncated, commitSha, sourceRevision, skipped);
            } finally {
                progress();
            }
        }

        @Override
        public void lost(String reason) {
            try {
                listener.lost(reason);
            } finally {
                progress();
            }
        }

        private void progress() {
            if (events != null) {
                CompletableFuture.runAsync(() -> events.publishEvent(new PipelineProgressEvent("BUILD:" + buildRunId)));
            }
        }
    }

    /** One run's transcript: sequence order, bounded by characters, oldest dropped first. */
    static final class Transcript {

        private final List<BuildLogChunk> chunks = new ArrayList<>();
        private long chars;

        synchronized void add(BuildLogChunk chunk) {
            chunks.add(chunk);
            chars += chunk.text().length();
            while (chars > MAX_TRANSCRIPT_CHARS && chunks.size() > 1) {
                BuildLogChunk dropped = chunks.removeFirst();
                chars -= dropped.text().length();
            }
        }

        synchronized List<BuildLogChunk> after(long after, int limit) {
            List<BuildLogChunk> out = new ArrayList<>();
            for (BuildLogChunk chunk : chunks) {
                if (chunk.sequence() <= after) {
                    continue;
                }
                if (out.size() == limit) {
                    break;
                }
                out.add(chunk);
            }
            return List.copyOf(out);
        }
    }
}
