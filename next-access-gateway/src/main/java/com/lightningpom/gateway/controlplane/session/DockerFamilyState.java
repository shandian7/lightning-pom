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

import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.SwarmFailureReason;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The Docker and Swarm frame families of one agent session: every map of answers, listeners and progress
 * sinks the console's Docker console drives, and the one place that ends them all when the session dies.
 *
 * <p>Extracted from {@link AgentSession} so each family's maps and their reasons live together
 * instead of as eighteen sibling fields on a 970-line class; the session's public per-family methods stay
 * where they were and delegate here.
 */
final class DockerFamilyState {

    private final PendingAnswers<AgentSession.DockerListAnswer> dockerAwaiting = new PendingAnswers<>();

    private final PendingAnswers<AgentSession.SwarmListAnswer> swarmAwaiting = new PendingAnswers<>();

    private final PendingAnswers<SwarmServiceActionResult> swarmActions = new PendingAnswers<>();

    /** Whole-service upserts this session is waiting for; the answer carries the id the engine assigned. */
    private final PendingAnswers<SwarmServiceUpsertResult> swarmUpserts = new PendingAnswers<>();

    /** Actions this session is waiting for; the answer is the engine's acceptance, not the new container state. */
    private final PendingAnswers<DockerActionResult> dockerActions = new PendingAnswers<>();

    /**
     * Pulls in flight, each with the sink its progress frames go to. The sink is removed with the future:
     * an abandoned pull that kept receiving ticks would grow a progress map nobody reads.
     */
    private final PendingAnswers<DockerPullResult> dockerPulls = new PendingAnswers<>();

    private final Map<String, Consumer<DockerPullProgress>> dockerPullProgress = new ConcurrentHashMap<>();

    /** Image removals in flight; a pull's three frames collapse to one answer here because nothing streams. */
    private final PendingAnswers<DockerImageRemoveResult> dockerImageRemoves = new PendingAnswers<>();

    /**
     * Log streams this session is carrying, each with the listener its chunks go to. Separate from the pull and
     * action maps for the same reason they are separate from each other: a log stream ends through three frames
     * and its own handle, not through a future that one answer completes, and only one terminal may reach a
     * listener.
     */
    private final Map<String, DockerLogWaiter> dockerLogs = new ConcurrentHashMap<>();

    /**
     * Interactive exec sessions this session is carrying, each with the listener its output goes to. A third
     * map rather than a share of the log one because the two conversations have different terminals: a log
     * stream closes with a reason, while an exec ends with an engine exit code or a failure, and an operator may
     * hold both at once. Only one terminal may reach a listener, which is what the waiter's monitor is for.
     */
    private final Map<String, DockerExecWaiter> dockerExecs = new ConcurrentHashMap<>();

    CompletableFuture<AgentSession.DockerListAnswer> stageDocker(String requestId) {
        return dockerAwaiting.stage(requestId);
    }

    void abandonDocker(String requestId) {
        dockerAwaiting.abandon(requestId);
    }

    void deliverDocker(AgentSession.DockerListAnswer answer) {
        dockerAwaiting.deliver(answer.requestId(), answer);
    }

    boolean failDockerLog(String requestId, String reason) {
        DockerLogWaiter waiter = dockerLogs.remove(requestId);
        if (waiter == null) {
            return false;
        }
        waiter.failed(reason);
        return true;
    }

    boolean failDockerExec(String requestId, String reason) {
        DockerExecWaiter waiter = dockerExecs.remove(requestId);
        if (waiter == null) {
            return false;
        }
        waiter.failed(reason);
        return true;
    }

    void failSwarm(String requestId, String reason) {
        swarmAwaiting.fail(requestId, new DockerRejectedException(swarmReason(reason), reason));
        swarmActions.fail(requestId, new DockerRejectedException(swarmReason(reason), reason));
        swarmUpserts.fail(requestId, new DockerRejectedException(swarmReason(reason), reason));
    }

    /**
     * The agent's own reason codes, in the vocabulary the control plane answers with. A reason this table does
     * not know is a generic failure: the agent is trusted, but a code nobody mapped must not be guessed into a
     * status an operator would read as something specific.
     */
    private static DockerRejectedException.Reason swarmReason(String reason) {
        try {
            return switch (SwarmFailureReason.valueOf(reason)) {
                case SWARM_UNAVAILABLE -> DockerRejectedException.Reason.SWARM_UNAVAILABLE;
                case SWARM_REJECTED -> DockerRejectedException.Reason.SWARM_REJECTED;
            };
        } catch (IllegalArgumentException e) {
            return DockerRejectedException.Reason.FAILED;
        }
    }

    CompletableFuture<AgentSession.SwarmListAnswer> stageSwarm(String requestId) {
        return swarmAwaiting.stage(requestId);
    }

    void abandonSwarm(String requestId) {
        swarmAwaiting.abandon(requestId);
    }

    void deliverSwarm(AgentSession.SwarmListAnswer answer) {
        swarmAwaiting.deliver(answer.requestId(), answer);
    }

    CompletableFuture<SwarmServiceActionResult> stageSwarmAction(String requestId) {
        return swarmActions.stage(requestId);
    }

    void abandonSwarmAction(String requestId) {
        swarmActions.abandon(requestId);
    }

    void deliverSwarmAction(SwarmServiceActionResult result) {
        swarmActions.deliver(result.requestId(), result);
    }

    CompletableFuture<SwarmServiceUpsertResult> stageSwarmUpsert(String requestId) {
        return swarmUpserts.stage(requestId);
    }

    void abandonSwarmUpsert(String requestId) {
        swarmUpserts.abandon(requestId);
    }

    void deliverSwarmUpsert(SwarmServiceUpsertResult result) {
        swarmUpserts.deliver(result.requestId(), result);
    }

    /** Registers one log stream before its open frame is sent, so the first chunk cannot race the stage. */
    void stageDockerLog(String requestId, DockerLogListener listener) {
        dockerLogs.put(requestId, new DockerLogWaiter(listener));
    }

    /** Drops one stream the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerLog(String requestId) {
        dockerLogs.remove(requestId);
    }

    /** Chunks are dropped when nobody drives that stream: a late frame is not an error, and keeping it would grow a map. */
    void deliverDockerLogChunk(DockerLogChunk chunk) {
        DockerLogWaiter waiter = dockerLogs.get(chunk.requestId());
        if (waiter != null) {
            waiter.chunk(chunk.text());
        }
    }

    void deliverDockerLogClose(DockerLogClose close) {
        DockerLogWaiter waiter = dockerLogs.remove(close.requestId());
        if (waiter != null) {
            waiter.closed(close.reason());
        }
    }

    /** Registers one exec session before its open frame is sent, so the first output cannot race the stage. */
    void stageDockerExec(String requestId, DockerExecListener listener) {
        dockerExecs.put(requestId, new DockerExecWaiter(listener));
    }

    /** Drops one session the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerExec(String requestId) {
        dockerExecs.remove(requestId);
    }

    /**
     * Output is dropped when nobody drives that session: a late frame for a terminal the caller closed is not
     * an error, and keeping it would grow a map.
     */
    void deliverDockerExecOutput(DockerExecOutput output) {
        DockerExecWaiter waiter = dockerExecs.get(output.requestId());
        if (waiter != null) {
            waiter.output(output.stream(), output.text());
        }
    }

    /** The process ended; the waiter is removed before the listener hears the one terminal it gets. */
    void deliverDockerExecExit(DockerExecExit exit) {
        DockerExecWaiter waiter = dockerExecs.remove(exit.requestId());
        if (waiter != null) {
            waiter.exit(exit.exitCode());
        }
    }

    CompletableFuture<DockerPullResult> stageDockerPull(String requestId, Consumer<DockerPullProgress> progress) {
        dockerPullProgress.put(requestId, progress);
        return dockerPulls.stage(requestId);
    }

    void abandonDockerPull(String requestId) {
        dockerPulls.abandon(requestId);
        dockerPullProgress.remove(requestId);
    }

    void deliverDockerPull(DockerPullResult result) {
        dockerPullProgress.remove(result.requestId());
        dockerPulls.deliver(result.requestId(), result);
    }

    void deliverDockerPullProgress(DockerPullProgress progress) {
        Consumer<DockerPullProgress> sink = dockerPullProgress.get(progress.requestId());
        if (sink != null) {
            sink.accept(progress);
        }
    }

    CompletableFuture<DockerImageRemoveResult> stageDockerImageRemove(String requestId) {
        return dockerImageRemoves.stage(requestId);
    }

    void abandonDockerImageRemove(String requestId) {
        dockerImageRemoves.abandon(requestId);
    }

    void deliverDockerImageRemove(DockerImageRemoveResult result) {
        dockerImageRemoves.deliver(result.requestId(), result);
    }

    CompletableFuture<DockerActionResult> stageDockerAction(String requestId) {
        return dockerActions.stage(requestId);
    }

    void abandonDockerAction(String requestId) {
        dockerActions.abandon(requestId);
    }

    void deliverDockerAction(DockerActionResult result) {
        dockerActions.deliver(result.requestId(), result);
    }

    /**
     * Fails one Docker or Swarm conversation from this side. The reason arrives as the agent's text and lands
     * wherever that conversation parks: the listing, the action, the pull, the removal - and the log and exec
     * streams, whose terminal is a sentence rather than a future.
     */
    void failOne(String requestId, String reason) {
        DockerRejectedException failure = new DockerRejectedException(DockerRejectedException.Reason.FAILED, reason);
        failDockerLog(requestId, reason);
        failDockerExec(requestId, reason);
        failSwarm(requestId, reason);
        dockerAwaiting.fail(requestId, failure);
        dockerActions.fail(requestId, failure);
        dockerPulls.fail(requestId, failure);
        dockerPullProgress.remove(requestId);
        dockerImageRemoves.fail(requestId, failure);
    }

    /**
     * Ends every Docker and Swarm waiter on a session that has closed. A listing, an action, a pull and an
     * image removal all wait on a future that only a frame can complete; the socket that would have carried
     * that frame is gone, so leaving them parked reports "the machine is slow" for a machine that is no longer
     * there. The pull's progress sink goes with its future: a cancelled pull that kept receiving ticks would
     * grow a map nobody reads.
     */
    void abandonAll(DockerRejectedException gone) {
        dockerAwaiting.failAll(gone);
        dockerActions.failAll(gone);
        swarmActions.failAll(gone);
        swarmUpserts.failAll(gone);
        dockerPulls.failAll(gone);
        dockerPullProgress.clear();
        dockerImageRemoves.failAll(gone);
        // A log listener has no future to complete; its one terminal is the answer, and the sentence has to say
        // the session ended rather than let a quiet stream look like a slow engine.
        dockerLogs.values().forEach(waiter -> waiter.failed(DockerRejectedException.Reason.SESSION_GONE.name()));
        dockerLogs.clear();
        // An exec terminal has the same shape and a second way to end, so the sentence is the same: the socket
        // that would have carried its exit is gone, and the machine's own side stops the process when it sees
        // the session end.
        dockerExecs.values().forEach(waiter -> waiter.failed(DockerRejectedException.Reason.SESSION_GONE.name()));
        dockerExecs.clear();
        // A Swarm listing is a future like the rest, and the socket that would have carried its rows is gone.
        swarmAwaiting.failAll(gone);
    }
}
