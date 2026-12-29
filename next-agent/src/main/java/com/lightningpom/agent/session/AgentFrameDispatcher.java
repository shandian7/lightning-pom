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
package com.lightningpom.agent.session;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.agent.upgrade.AgentUpgradeWorker;
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Decodes one inbound frame and routes it to the responsibility that owns its answer: the handshake to the
 * session lifecycle, commands and Docker to the virtual-thread executor, file frames to the two file roles, and a
 * heartbeat echo back to the caller waiting for it.
 *
 * <p>Nothing here blocks the socket reader. A command, a container action or a listing is submitted and the reader
 * asks for the next frame; an engine socket or a long command that held the reader would stall heartbeats and every
 * frame behind them. The one exception is the Ed25519 signature over a challenge, which is a computation rather
 * than a wait.
 *
 * <p>A frame that does not decode is the server's problem to report: {@code decode}/{@code body} throw
 * {@code InvalidFrameException}, the lifecycle swallows it in the listener, and the session survives. That is why
 * this class never calls the transport directly for a failed frame - it only completes or fails the handshake it
 * was told about.
 */
final class AgentFrameDispatcher {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private static final long HEARTBEAT_ECHO_TIMEOUT_SECONDS = 10;

    private final FrameCodec codec = new FrameCodec();
    private final PrivateKey privateKey;
    private final AgentFileRoles files;
    private final AgentFrameSender sender;
    private final Consumer<HelloAck> acknowledgement;
    private final Consumer<String> rejection;
    private final ExecutorService commands = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-command-", 0).factory());
    private final AgentCommandDispatch dispatch;
    private final FileFrameRouter fileRouter;
    private final AgentDockerWorker docker;
    private final AgentSwarmWorker swarm;
    private final AgentBuildWorker build;
    private final AgentServiceWorker services;
    private final AgentUpgradeWorker upgrade;
    private final AgentStageReports reports;
    private final AgentUpgradeFrames upgradeFrames;
    private final AgentWorkerFrameRouter workerFrames;

    private volatile CompletableFuture<Heartbeat> awaitingHeartbeat;

    AgentFrameDispatcher(
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            DockerSwarmDaemon swarm,
            BuildDaemon build,
            AgentFrameSender sender,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            Consumer<HelloAck> acknowledgement,
            Consumer<String> rejection) {
        this(
                privateKey,
                files,
                docker,
                swarm,
                build,
                sender,
                serviceLogs,
                serviceState,
                upgradeConfig,
                acknowledgement,
                rejection,
                com.lightningpom.agent.exec.ExecutionPolicy.shadowing(
                        com.lightningpom.agent.exec.ExecRoots.disabled(),
                        com.lightningpom.agent.exec.ExecutionEnvironment.baseline(),
                        Clock.systemUTC().instant().plus(Duration.ofDays(30))));
    }

    AgentFrameDispatcher(
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            DockerSwarmDaemon swarm,
            BuildDaemon build,
            AgentFrameSender sender,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            Consumer<HelloAck> acknowledgement,
            Consumer<String> rejection,
            com.lightningpom.agent.exec.ExecutionPolicy policy) {
        this.privateKey = privateKey;
        this.files = files;
        this.sender = sender;
        this.acknowledgement = acknowledgement;
        this.rejection = rejection;
        this.docker = new AgentDockerWorker(docker, commands, sender);
        this.swarm = new AgentSwarmWorker(swarm, commands, sender);
        this.build = new AgentBuildWorker(build, commands, sender);
        this.services = new AgentServiceWorker(sender, ServiceSupervision.DEFAULT, serviceLogs, serviceState, policy);
        this.upgrade = upgradeConfig == null
                ? null
                : new AgentUpgradeWorker(
                        upgradeConfig.trust(),
                        upgradeConfig.serviceManager(),
                        upgradeConfig.serviceManagerPrefix(),
                        upgradeConfig.currentVersion(),
                        upgradeConfig.allowDowngrade(),
                        upgradeConfig.dataDirectory(),
                        upgradeConfig.appHome(),
                        sender::send,
                        upgradeConfig.exitHook());
        this.dispatch = new AgentCommandDispatch(sender, policy);
        this.upgradeFrames = new AgentUpgradeFrames(upgrade, sender);
        this.fileRouter = new FileFrameRouter(codec, files, upgrade, sender, commands, upgradeFrames);
        this.reports = new AgentStageReports(sender, this.build, dispatch.runningIds(), dispatch.stopMap());
        this.workerFrames =
                new AgentWorkerFrameRouter(codec, commands, this.docker, this.swarm, this.build, this.services);
    }

    /** Whether this agent advertises {@code agent.upgrade}: a worker exists and its anchor and staging are usable. */
    boolean advertisesUpgrade() {
        return upgrade != null && upgrade.canUpgrade();
    }

    /**
     * Whether this agent declares the {@code exec.policy} capability: a control plane may only send the V2
     * dispatch frame to a machine that has both local execution roots and an enforcing policy. A shadow
     * machine has the code but has not yet said where commands may run, so it never claims the capability —
     * advertising it early would let a peer send a root-scoped frame to a machine that cannot honour it.
     */
    boolean advertisesExecPolicy() {
        return dispatch.advertisesExecPolicy();
    }

    /** Reports a helper outcome recorded before this session (a restart after an upgrade), if any. */
    void reportPendingUpgrade() {
        if (upgrade != null) {
            upgrade.reportPendingOutcome();
        }
    }

    /**
     * Handles one complete frame. Unchecked on purpose: {@code InvalidFrameException} is the one failure the
     * listener is documented to swallow, and every other runtime failure belongs to the operation that threw it.
     */
    void handle(String payload) {
        DecodedFrame frame = codec.decode(payload);
        switch (frame.type()) {
            case CHALLENGE -> answerChallenge(frame);
            case HELLO_ACK -> acknowledgement.accept(codec.body(frame, HelloAck.class));
            case COMMAND_DISPATCH_V2 -> {
                com.lightningpom.protocol.CommandExecutionSpec spec =
                        codec.body(frame, com.lightningpom.protocol.CommandExecutionSpec.class);
                commands.execute(() -> dispatch.run(spec));
            }
            case COMMAND_ABORT -> dispatch.abort(codec.body(frame, CommandAbort.class));
            case HEARTBEAT -> answerHeartbeat(frame);
            case ERROR -> rejection.accept("control plane rejected the session: " + payload);
            case STAGE_ACTIVITY_ACK -> reports.activityAck(codec.body(frame, StageActivityAck.class));
            default -> {
                if (!fileRouter.dispatchFileAndUpgrade(frame) && !workerFrames.dispatch(frame)) {
                    // Unknown to the agent; ignore. Logged at debug so a newer peer's frame leaves a trace
                    // without turning a benign append-only skip into an operator-facing warning.
                    LOG.log(
                            System.Logger.Level.DEBUG,
                            () -> "ignoring an unknown frame type "
                                    + frame.type().code());
                }
            }
        }
    }

    private void answerChallenge(DecodedFrame frame) {
        Challenge challenge = codec.body(frame, Challenge.class);
        byte[] input = Ed25519.signingInput(challenge.sessionId(), challenge.nonce());
        var signature = Ed25519.sign(privateKey, input);
        sender.send(MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(challenge.sessionId(), signature));
    }

    private void answerHeartbeat(DecodedFrame frame) {
        CompletableFuture<Heartbeat> echo = awaitingHeartbeat;
        awaitingHeartbeat = null;
        if (echo != null) {
            echo.complete(codec.body(frame, Heartbeat.class));
        }
    }

    /** Sends one host resource sample; a lost frame costs one interval and the next sample replaces it. */
    void nodeMetrics(NodeMetrics metrics) {
        reports.nodeMetrics(metrics);
    }

    /**
     * Reports what this machine is still running, including nothing. Sent after the handshake and after each
     * heartbeat: the empty list is a fact the control plane can only learn if it is said out loud, and a
     * process the platform has already written off is otherwise invisible to it.
     */
    void stageActivity() {
        reports.stageActivity();
    }

    /** Sends one heartbeat and returns the control plane's echo, proving the session is still served. */
    Heartbeat heartbeat(long uptimeMillis) {
        CompletableFuture<Heartbeat> echo = new CompletableFuture<>();
        awaitingHeartbeat = echo;
        sender.send(
                MsgType.HEARTBEAT,
                new Heartbeat(
                        uptimeMillis,
                        ProtocolVersion.CURRENT,
                        dispatch.runningIds().stream().sorted().toList(),
                        files.completedTransferIds()));
        try {
            return echo.get(HEARTBEAT_ECHO_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted awaiting heartbeat", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("no heartbeat echo", e);
        }
    }

    /**
     * Cancels the log stream and the exec session the ended session owned. A reconnect reuses this dispatcher
     * and the same worker, so those requests belong to the old socket; they must stop before the next attempt
     * can send on the new one.
     */
    void sessionEnded() {
        docker.sessionEnded();
        swarm.sessionEnded();
        build.sessionEnded();
        if (upgrade != null) {
            upgrade.sessionEnded();
        }
    }

    /**
     * Stops the log streams and exec sessions, then the executor, then a heartbeat waiter still parked on it;
     * called by the lifecycle on close. The order matters: cancelling a stream while the transport is still
     * there is what lets its engine callback close, instead of an interrupt leaving a reader behind a socket
     * nobody can send on.
     */
    void close() {
        docker.close();
        swarm.close();
        build.close();
        services.close();
        commands.shutdownNow();
        CompletableFuture<Heartbeat> echo = awaitingHeartbeat;
        awaitingHeartbeat = null;
        if (echo != null) {
            echo.completeExceptionally(new IllegalStateException("agent session closed"));
        }
    }
}
