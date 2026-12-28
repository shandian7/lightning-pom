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

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.SvnInfoResult;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The advertised capabilities, the build sessions and the SVN revision polls of one agent connection.
 *
 * <p>The middle of {@link AgentSession}'s support hierarchy: above the Docker/Swarm and service/file/upgrade
 * families, below the awaiting
 * commands and transfer queues. A capability is read rather than guessed because an agent that never advertised
 * a message type ignores it; a build or poll is staged before its request frame goes out so the first answer
 * cannot race the stage.
 */
abstract class AgentSessionTracks extends AgentSessionDockerFamilies {

    /** What the agent advertised at HELLO time; empty until it does. */
    private volatile List<String> capabilities = List.of();

    /**
     * Build sessions this runner is carrying, one per run. A separate map because the terminal is different:
     * a build ends with the command's exit code or a platform reason, and the gateway keeps the transcript
     * itself - this map only routes frames to the right listener. One terminal may reach a listener.
     */
    private final Map<String, BuildWaiter> builds = new ConcurrentHashMap<>();

    /**
     * SVN revision polls this runner is carrying. One future per request: the caller blocks on it for
     * a read that has no transcript and no run row, so an answer that never comes must end as an exception the
     * scheduler can log rather than a scan that waits forever.
     */
    private final PendingAnswers<SvnInfoResult> svnInfos = new PendingAnswers<>();

    protected AgentSessionTracks(AgentRecord agent) {
        super(agent);
    }

    /**
     * Records what the agent said it can do, at HELLO time.
     *
     * <p>An agent that does not know a message type ignores the frame rather than reporting it, so a request
     * for something it never advertised would hang until the transfer expires. Asking first turns that into
     * an answer the operator can read.
     */
    public void advertise(List<String> advertised) {
        capabilities = advertised == null ? List.of() : List.copyOf(advertised);
    }

    List<String> capabilities() {
        return capabilities;
    }

    boolean supportsFiles() {
        return capabilities.contains("files");
    }

    boolean supportsUpgrade() {
        return capabilities.contains("agent.upgrade");
    }

    boolean supportsCommandAbort() {
        return capabilities.contains("command-abort");
    }

    /**
     * Whether this machine declared local execution roots and an enforcing policy, which is the only condition
     * under which a root-scoped V2 dispatch may be sent. An older agent never names the capability; reading
     * absence as "send the old frame" is a decision the caller makes explicitly, not a silent fallback here.
     */
    boolean supportsExecPolicy() {
        return capabilities.contains("exec.policy");
    }

    /**
     * Whether this agent's heartbeat really carries the commands it is running. An agent that predates the
     * field reports an empty list every time, so reconciling against it would call every command lost.
     */
    boolean reportsRunningCommands() {
        return capabilities.contains("running-commands");
    }

    /**
     * Whether this agent's heartbeat carries the pushes it has published. An agent that predates the field
     * reports none, so reconciling against it would close nothing — the same reason as
     * {@link #reportsRunningCommands()}: an empty report must not be read as "the machine has no orphans".
     */
    boolean reportsCompletedTransfers() {
        return capabilities.contains("transfer-reconcile");
    }

    boolean supportsDocker() {
        return capabilities.contains("docker");
    }

    /**
     * Whether this machine advertised the Swarm frames.
     *
     * <p>The capability says the agent understands the Swarm frames; it says nothing about this machine being a
     * Swarm manager, which is the engine's answer to give.
     */
    boolean supportsSwarm() {
        return capabilities.contains("docker.swarm");
    }

    /** Whether this machine advertised the build session capability. */
    boolean supportsBuild() {
        return capabilities.contains("build");
    }

    /** Whether this runner advertised the SVN build path. */
    boolean supportsSvn() {
        return capabilities.contains("build.svn");
    }

    /** Whether this machine advertised the constant-service supervisor. */
    boolean supportsProcessRun() {
        return capabilities.contains("process.run");
    }

    /** Registers one build before its open frame is sent, so the first chunk cannot race the stage. */
    void stageBuild(String requestId, BuildListener listener) {
        builds.put(requestId, new BuildWaiter(listener));
    }

    /** Drops one build the gateway stopped caring about, without answering the listener that closed it. */
    void abandonBuild(String requestId) {
        builds.remove(requestId);
    }

    /** Chunks are dropped when nobody drives that build: a late frame is not an error, and keeping it would grow a map. */
    void deliverBuildChunk(BuildLogChunk chunk) {
        BuildWaiter waiter = builds.get(chunk.requestId());
        if (waiter != null) {
            waiter.chunk(chunk);
        }
    }

    /** The build ended; the waiter is removed before the listener hears its one terminal. */
    void deliverBuildEnd(BuildEnd end) {
        BuildWaiter waiter = builds.remove(end.requestId());
        if (waiter != null) {
            waiter.ended(end);
        }
    }

    /** Ends one build from this side; the answer says whether this caller was the one that ended it. */
    boolean failBuild(String requestId, String reason) {
        BuildWaiter waiter = builds.remove(requestId);
        if (waiter == null) {
            return false;
        }
        waiter.lost(reason);
        return true;
    }

    /** Fails every build this session is carrying; the reason is the platform's own sentence for a lost runner. */
    void abandonBuilds(String reason) {
        builds.values().forEach(waiter -> waiter.lost(reason));
        builds.clear();
    }

    /** Registers one SVN poll before its request frame is sent, so the answer cannot race the stage. */
    CompletableFuture<SvnInfoResult> stageSvnInfo(String requestId) {
        return svnInfos.stage(requestId);
    }

    /** Drops one poll the gateway stopped waiting for; a late answer finds nobody and is ignored. */
    void abandonSvnInfo(String requestId) {
        svnInfos.abandon(requestId);
    }

    /** One poll answered; the waiter is removed before the caller hears it. */
    void deliverSvnInfo(SvnInfoResult answer) {
        svnInfos.deliver(answer.requestId(), answer);
    }

    /** Ends every SVN poll with the given failure; the scheduler must hear the answer will never arrive. */
    void failAllSvnInfos(AgentUnreachableException gone) {
        svnInfos.failAll(gone);
    }
}
