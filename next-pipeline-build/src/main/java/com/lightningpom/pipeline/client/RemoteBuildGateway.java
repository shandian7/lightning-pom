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
package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The build session as this process reaches it: another service holds the runner's socket, so this asks that
 * service to open the run and then reads back what the run printed and how it ended.
 *
 * <p>The frames never cross - only the three things a caller without a socket can ask for: which runner, the
 * transcript, the outcome. The transcript is a poll rather than a stream because the peer already keeps it
 * bounded per run; the outcome is the part that did not exist before, recorded by the listener the peer attaches
 * when it opens the frame.
 */
final class RemoteBuildGateway implements BuildGateway {

    private static final String SERVICE = "access-gateway";
    private static final long POLL_INTERVAL_MILLIS = 250L;

    private final RestClient http;

    RemoteBuildGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind) {
        AgentView answer = call(
                "chooseRunner",
                () -> http.post()
                        .uri("/internal/build-gateway/choose-runner")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new RunnerChoice(tenant.value().toString(), requestedRunnerId, kind.name()))
                        .retrieve()
                        .body(AgentView.class));
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered chooseRunner with no runner");
        }
        return answer.toRecord();
    }

    @Override
    public void open(AgentRecord runner, BuildOpen request, BuildListener listener) {
        watch(runner, request.requestId(), () -> post("/open", runner, request, Opened.class));
        listen(request.requestId(), listener);
    }

    @Override
    public void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener) {
        watch(runner, request.requestId(), () -> post("/open-docker", runner, request, Opened.class));
        listen(request.requestId(), listener);
    }

    @Override
    public void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener) {
        watch(runner, request.requestId(), () -> post("/open-svn", runner, request, Opened.class));
        listen(request.requestId(), listener);
    }

    @Override
    public SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request) {
        SvnInfoResult answer = call("readSvnRevision", () -> post("/svn-info", runner, request, SvnInfoResult.class));
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered the svn poll with nothing");
        }
        return answer;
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
        call(
                "cancel",
                () -> http.post()
                        .uri("/internal/build-gateway/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new CancelRequest(
                                runnerId.value().toString(),
                                requestId,
                                runId,
                                stageRunId,
                                attempt,
                                ackToken,
                                ackRequired))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public List<BuildLogChunk> chunks(String requestId, long after, int limit) {
        BuildLogChunk[] answer = call(
                "chunks",
                () -> http.get()
                        .uri(uri -> uri.path("/internal/build-gateway/chunks")
                                .queryParam("requestId", requestId)
                                .queryParam("after", after)
                                .queryParam("limit", Math.min(limit, 2_000))
                                .build())
                        .retrieve()
                        .body(BuildLogChunk[].class));
        return answer == null ? List.of() : List.of(answer);
    }

    /** Opens the run on the peer; the request id doubles as the run id, as it does over the socket. */
    private void watch(AgentRecord runner, String requestId, java.util.function.Supplier<Object> opened) {
        Object answer = call("openBuild", opened);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " did not open build " + requestId);
        }
    }

    /**
     * Feeds one listener from the peer's transcript until the peer records how the run ended.
     *
     * <p>Runs on its own daemon thread because the caller is not waiting: it staged the run and moved on, exactly
     * as it would with the socket in hand. The transcript read is a poll, so an interrupted or dead caller leaves
     * the peer's buffer alone - the run row is the tenant's record either way.
     */
    private void listen(String requestId, BuildListener listener) {
        Thread.ofPlatform().daemon().name("build-follow-" + requestId).start(() -> follow(requestId, listener));
    }

    private void follow(String requestId, BuildListener listener) {
        long after = 0L;
        while (true) {
            for (BuildLogChunk chunk : chunks(requestId, after, 2_000)) {
                listener.chunk(chunk);
                after = Math.max(after, chunk.sequence());
            }
            Outcome outcome = outcome(requestId);
            if (outcome != null) {
                if (outcome.lostReason() == null) {
                    listener.ended(
                            outcome.exitCode(),
                            outcome.failed(),
                            outcome.logTruncated(),
                            outcome.commitSha(),
                            outcome.sourceRevision(),
                            outcome.skipped());
                } else {
                    listener.lost(outcome.lostReason());
                }
                return;
            }
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                listener.lost("the following reader was interrupted");
                return;
            }
        }
    }

    private Outcome outcome(String requestId) {
        return call(
                "buildOutcome",
                () -> http.get()
                        .uri("/internal/build-gateway/outcome/" + requestId)
                        .retrieve()
                        .onStatus(status -> status.value() == 404, (request, response) -> {})
                        .body(Outcome.class));
    }

    private <T> T post(String path, AgentRecord runner, Object body, Class<T> type) {
        return http.post()
                .uri("/internal/build-gateway" + path)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.add(
                        "X-LightningPom-Tenant", runner.tenant().value().toString()))
                .headers(headers ->
                        headers.add("X-LightningPom-Agent", runner.id().value().toString()))
                .body(body)
                .retrieve()
                .body(type);
    }

    private <T> T call(String operation, java.util.function.Supplier<T> call) {
        return RemoteCall.call(SERVICE, operation, call);
    }

    public record RunnerChoice(String tenant, String requestedRunnerId, String kind) {}

    public record CancelRequest(
            String agentId,
            String requestId,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {}

    public record Opened(String requestId) {}

    /** The peer's outcome record; the 404-while-running case arrives as null. */
    public record Outcome(
            Integer exitCode,
            String failed,
            boolean logTruncated,
            String commitSha,
            String sourceRevision,
            boolean skipped,
            String lostReason) {}

    /** The roster row in wire shape, matched field for field with the peer's own view. */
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
