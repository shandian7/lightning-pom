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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The build session's door: which runner runs it, what it printed, and how it ended.
 *
 * <p>The frames themselves never leave this process - they travel over the agent socket this service holds. What
 * crosses instead is what a caller who does not hold the socket actually asks: pick a runner, open one run, read
 * its transcript, learn its outcome, cancel it. The transcript buffer already lives here; the outcome did not, so
 * the open below attaches a listener that records exactly one terminal per run, which is what lets another
 * process wait for a build without holding a frame.
 *
 * <p>Chunk reads are polls, not a stream: the buffer is bounded per run anyway, and a poller that dies leaves the
 * run row - which is the tenant's record - untouched. That is the same trade the operator-facing transcript makes.
 */
@RestController
@RequestMapping("/internal/build-gateway")
public class BuildGatewayInternalController {

    /** Two hundred outcomes: more than an operator can watch at once, older ones evicted first. */
    private static final int MAX_OUTCOMES = 200;

    private static final String TENANT_HEADER = "X-LightningPom-Tenant";
    private static final String AGENT_HEADER = "X-LightningPom-Agent";

    private final BuildGateway builds;
    private final AgentStore agents;

    /** Access-ordered so the least recently finished run is the first to go. */
    private final Map<String, Outcome> outcomes = new BoundedAccessMap<>(MAX_OUTCOMES);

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

    public BuildGatewayInternalController(BuildGateway builds, AgentStore agents) {
        this.builds = builds;
        this.agents = agents;
    }

    /** Which runner will run this build; the same choice the operator-facing start would make. */
    @PostMapping("/choose-runner")
    public AgentView chooseRunner(@RequestBody RunnerChoice choice) {
        return AgentView.of(
                builds.chooseRunner(TenantId.parse(choice.tenant()), choice.requestedRunnerId(), choice.kind()));
    }

    @PostMapping("/open")
    public Opened open(@RequestHeader HttpHeaders headers, @RequestBody BuildOpen request) {
        return open(headers, request.requestId(), (runner, listener) -> builds.open(runner, request, listener));
    }

    @PostMapping("/open-docker")
    public Opened openDocker(@RequestHeader HttpHeaders headers, @RequestBody DockerBuildOpen request) {
        return open(headers, request.requestId(), (runner, listener) -> builds.openDocker(runner, request, listener));
    }

    @PostMapping("/open-svn")
    public Opened openSvn(@RequestHeader HttpHeaders headers, @RequestBody SvnBuildOpen request) {
        return open(headers, request.requestId(), (runner, listener) -> builds.openSvn(runner, request, listener));
    }

    private Opened open(HttpHeaders headers, String requestId, OpenCall call) {
        AgentRecord runner = runner(headers);
        call.open(runner, recording(requestId));
        return new Opened(requestId);
    }

    /**
     * The machine the calling service named in the headers: the body is the frame itself, so the identity of
     * the runner it goes to cannot also be a body field.
     */
    private AgentRecord runner(HttpHeaders headers) {
        String tenant = headers.getFirst(TENANT_HEADER);
        String agentId = headers.getFirst(AGENT_HEADER);
        if (tenant == null || tenant.isBlank() || agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("an internal build call must name its tenant and runner");
        }
        return agents.findById(TenantId.parse(tenant), new AgentId(UUID.fromString(agentId)))
                .orElseThrow();
    }

    /** The transcript, in order, after the sequence the caller has already seen. */
    @GetMapping("/chunks")
    public List<BuildLogChunk> chunks(
            @RequestParam String requestId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "200") int limit) {
        return builds.chunks(requestId, after, Math.min(limit, 2_000));
    }

    /**
     * How the run ended, or 404 while it is still running. The 404 is deliberate: a caller that polls learns
     * "not yet" from the status rather than from an empty body, and a run whose outcome was evicted reads the
     * same as one still going, which is what the transcript's own bounds promise anyway.
     */
    @GetMapping("/outcome/{requestId}")
    public ResponseEntity<Outcome> outcome(@PathVariable String requestId) {
        synchronized (outcomes) {
            Outcome answer = outcomes.get(requestId);
            return answer == null ? ResponseEntity.status(HttpStatus.NOT_FOUND).build() : ResponseEntity.ok(answer);
        }
    }

    /** One svn poll: same deadline the operator-facing read would apply. */
    @PostMapping("/svn-info")
    public SvnInfoResult svnInfo(@RequestHeader HttpHeaders headers, @RequestBody SvnInfoRequest request) {
        return builds.readSvnRevision(runner(headers), request);
    }

    /** Cancelling is named by the machine alone: the session this service holds is keyed on its id. */
    @PostMapping("/cancel")
    public void cancel(@RequestBody CancelRequest request) {
        builds.cancel(
                new AgentId(UUID.fromString(request.agentId())),
                request.requestId(),
                request.runId(),
                request.stageRunId(),
                request.attempt(),
                request.ackToken(),
                request.ackRequired());
    }

    /** Records the terminal into this process's own map; the transcript is the gateway's, not the listener's. */
    private BuildListener recording(String requestId) {
        return new BuildListener() {
            @Override
            public void chunk(BuildLogChunk chunk) {
                // Buffered by the gateway's own routing; nothing to do here.
            }

            @Override
            public void ended(
                    Integer exitCode,
                    String failed,
                    boolean logTruncated,
                    String commitSha,
                    String sourceRevision,
                    boolean skipped) {
                synchronized (outcomes) {
                    outcomes.put(
                            requestId,
                            new Outcome(exitCode, failed, logTruncated, commitSha, sourceRevision, skipped, null));
                }
            }

            @Override
            public void lost(String reason) {
                synchronized (outcomes) {
                    outcomes.put(requestId, new Outcome(null, null, false, null, null, false, reason));
                }
            }
        };
    }

    private interface OpenCall {
        void open(AgentRecord runner, BuildListener listener);
    }

    public record RunnerChoice(
            String tenant, String requestedRunnerId, com.lightningpom.core.build.RepositoryKind kind) {}

    public record Opened(String requestId) {}

    public record CancelRequest(
            String agentId,
            String requestId,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {}

    /** The one terminal of a run, as the caller's own listener would have received it. */
    public record Outcome(
            Integer exitCode,
            String failed,
            boolean logTruncated,
            String commitSha,
            String sourceRevision,
            boolean skipped,
            String lostReason) {}

    /** The roster row in wire shape; ids and times as text because a JSON reader has no platform types. */
    public record AgentView(
            String id,
            String tenant,
            String name,
            String publicKey,
            String agentVersion,
            Long enrolledAtEpochMillis,
            Long lastSeenAtEpochMillis,
            Long revokedAtEpochMillis,
            String kind) {

        static AgentView of(AgentRecord agent) {
            return new AgentView(
                    agent.id().value().toString(),
                    agent.tenant().value().toString(),
                    agent.name(),
                    agent.publicKey(),
                    agent.agentVersion(),
                    agent.enrolledAt().toEpochMilli(),
                    agent.lastSeenAt() == null ? null : agent.lastSeenAt().toEpochMilli(),
                    agent.revokedAt() == null ? null : agent.revokedAt().toEpochMilli(),
                    agent.kind().name());
        }

        AgentRecord toRecord() {
            return new AgentRecord(
                    new AgentId(UUID.fromString(id)),
                    TenantId.parse(tenant),
                    name,
                    publicKey,
                    agentVersion,
                    Instant.ofEpochMilli(enrolledAtEpochMillis),
                    lastSeenAtEpochMillis == null ? null : Instant.ofEpochMilli(lastSeenAtEpochMillis),
                    revokedAtEpochMillis == null ? null : Instant.ofEpochMilli(revokedAtEpochMillis),
                    SubjectKind.valueOf(kind));
        }
    }
}
