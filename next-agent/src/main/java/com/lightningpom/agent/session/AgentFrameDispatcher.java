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

import com.lightningpom.agent.exec.CommandRefusedException;
import com.lightningpom.agent.exec.CommandRunner;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.agent.upgrade.AgentUpgradeWorker;
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDeleteRequest;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileManageRequest;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.FilePullRequest;
import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SwarmListRequest;
import com.lightningpom.protocol.SwarmLogOpen;
import com.lightningpom.protocol.SwarmServiceActionRequest;
import com.lightningpom.protocol.SwarmServiceUpsertRequest;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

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
    private final CommandRunner runner;
    private final ExecutionPolicy policy;
    private final ExecutorService commands = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-command-", 0).factory());
    private final Semaphore commandPermits = new Semaphore(configuredMaxConcurrentCommands());
    private final AgentDockerWorker docker;
    private final AgentSwarmWorker swarm;
    private final AgentBuildWorker build;
    private final AgentServiceWorker services;
    private final AgentUpgradeWorker upgrade;

    /**
     * The commands this agent is executing right now, by id. The heartbeat reports it because the contract says
     * that field is how a control plane learns a command is still running.
     */
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /**
     * The stop frame last received for each running command. Kept only so the activity report can carry the
     * pipeline identity back: a command that never received an abort has a command id and nothing else, and the
     * platform is expected to resolve it. Removed with the command, so a stale token cannot outlive its process.
     */
    private final Map<String, CommandAbort> commandStops = new ConcurrentHashMap<>();

    private final Map<String, Boolean> commandAbortConfirmed = new ConcurrentHashMap<>();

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
                ExecutionPolicy.shadowing(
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
            ExecutionPolicy policy) {
        this.privateKey = privateKey;
        this.files = files;
        this.sender = sender;
        this.acknowledgement = acknowledgement;
        this.rejection = rejection;
        this.policy = Objects.requireNonNull(policy, "policy");
        this.runner = new CommandRunner(CommandRunner.DEFAULT_MAX_OUTPUT_BYTES, policy);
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
        return policy.roots().enabled() && policy.enforcing();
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
                commands.submit(() -> runV2(spec));
            }
            case COMMAND_ABORT -> abortCommand(frame);
            case FILE_OPEN, FILE_CHUNK, FILE_CLOSE -> routePush(frame);
            case AGENT_UPGRADE_OFFER -> handleUpgradeOffer(frame);
            case AGENT_UPGRADE_APPLY -> handleUpgradeApply(frame);
            case FILE_PULL_REQUEST,
                    FILE_ACK,
                    FILE_FINISHED,
                    FILE_MANAGE_REQUEST,
                    FILE_WRITE_REQUEST,
                    FILE_DELETE_REQUEST,
                    FILE_CANCEL -> handleFile(frame);
            case DOCKER_ACTION_REQUEST,
                    DOCKER_PULL_REQUEST,
                    DOCKER_PULL_CANCEL,
                    DOCKER_IMAGE_REMOVE_REQUEST,
                    DOCKER_LIST_REQUEST,
                    DOCKER_LOG_OPEN,
                    DOCKER_LOG_CANCEL,
                    DOCKER_EXEC_OPEN,
                    DOCKER_EXEC_INPUT,
                    DOCKER_EXEC_CLOSE,
                    DOCKER_EXEC_CANCEL -> handleDocker(frame);
            case SWARM_LIST_REQUEST,
                    SWARM_SERVICE_ACTION_REQUEST,
                    SWARM_SERVICE_UPSERT_REQUEST,
                    SWARM_LOG_OPEN,
                    SWARM_LOG_CANCEL -> handleSwarm(frame);
            case BUILD_OPEN, DOCKER_BUILD_OPEN, SVN_BUILD_OPEN, SVN_INFO_REQUEST, BUILD_CANCEL -> handleBuild(frame);
            case SERVICE_DEFINITION, SERVICE_DESIRED_STATE, SERVICE_LOG_REQUEST, SERVICE_SNAPSHOT ->
                handleService(frame);
            case HEARTBEAT -> answerHeartbeat(frame);
            case ERROR -> rejection.accept("control plane rejected the session: " + payload);
            case STAGE_ACTIVITY_ACK -> activityAck(codec.body(frame, StageActivityAck.class));
            default -> {
                // Unknown to the agent; ignore. Logged at debug so a newer peer's frame leaves a trace
                // without turning a benign append-only skip into an operator-facing warning.
                LOG.log(
                        System.Logger.Level.DEBUG,
                        () -> "ignoring an unknown frame type " + frame.type().code());
            }
        }
    }

    private void answerChallenge(DecodedFrame frame) {
        Challenge challenge = codec.body(frame, Challenge.class);
        byte[] input = Ed25519.signingInput(challenge.sessionId(), challenge.nonce());
        var signature = Ed25519.sign(privateKey, input);
        sender.send(MsgType.CHALLENGE_ANSWER, new ChallengeAnswer(challenge.sessionId(), signature));
    }

    private void abortCommand(DecodedFrame frame) {
        CommandAbort abort = codec.body(frame, CommandAbort.class);
        commandStops.put(abort.commandId(), abort);
        boolean wasRunning = running.contains(abort.commandId());
        boolean confirmed =
                abort.ackRequired() ? runner.abortConfirmed(abort.commandId()) : runner.abort(abort.commandId());
        commandAbortConfirmed.put(abort.commandId(), confirmed);
        if (abort.ackRequired() && !wasRunning) {
            sendCommandExitAck(abort, confirmed ? StageExitResult.ALREADY_EXITED : StageExitResult.NOT_FOUND);
        }
        if (!confirmed) {
            sender.send(
                    MsgType.ERROR,
                    new ErrorFrame(ErrorCode.NOT_FOUND, "no running command " + abort.commandId(), null));
        }
    }

    private void handleUpgradeOffer(DecodedFrame frame) {
        AgentUpgradeOffer offer = codec.body(frame, AgentUpgradeOffer.class);
        if (upgrade != null) {
            upgrade.handleOffer(offer);
        } else {
            sender.send(
                    MsgType.AGENT_UPGRADE_OFFER_ACK,
                    AgentUpgradeOfferAck.refuse(offer.upgradeId(), "self-upgrade is not configured"));
        }
    }

    private void handleUpgradeApply(DecodedFrame frame) {
        AgentUpgradeApply apply = codec.body(frame, AgentUpgradeApply.class);
        if (upgrade != null) {
            upgrade.handleApply(apply);
        } else {
            sender.send(
                    MsgType.AGENT_UPGRADE_APPLY_ACK,
                    AgentUpgradeApplyAck.refuse(apply.upgradeId(), "self-upgrade is not configured"));
        }
    }

    private void handleFile(DecodedFrame frame) {
        switch (frame.type()) {
            case FILE_PULL_REQUEST, FILE_ACK, FILE_FINISHED ->
                files.serves().handle(frame.type(), codec.body(frame, pullBodyTypeFor(frame.type())), sender::send);
            case FILE_MANAGE_REQUEST -> files.browse().handle(codec.body(frame, FileManageRequest.class), sender::send);
            case FILE_WRITE_REQUEST -> files.writes().handle(codec.body(frame, FileWriteRequest.class), sender::send);
            case FILE_DELETE_REQUEST -> {
                // A worker thread rather than the reader: the unlink is one call, but the root it lands in may
                // be a network filesystem, and a reader that waits on it stops delivering heartbeats.
                FileDeleteRequest delete = codec.body(frame, FileDeleteRequest.class);
                commands.submit(() -> files.deletes().handle(frame.type(), delete, sender::send));
            }
            case FILE_CANCEL -> {
                // Both roles get it. A cancel names a transfer, not a direction, and the agent is the only
                // party that knows which role was holding that id: the receiver deletes its partial, the
                // sender stops shipping, and the role that has never heard of the id ignores the frame.
                FileCancel cancelled = codec.body(frame, FileCancel.class);
                files.receives().handle(frame.type(), cancelled, sender::send);
                files.serves().handle(frame.type(), cancelled, sender::send);
            }
            default -> throw new IllegalStateException("not a file frame: " + frame.type());
        }
    }

    private void handleDocker(DecodedFrame frame) {
        switch (frame.type()) {
            case DOCKER_ACTION_REQUEST -> docker.action(codec.body(frame, DockerActionRequest.class));
            case DOCKER_PULL_REQUEST -> docker.pull(codec.body(frame, DockerPullRequest.class));
            case DOCKER_PULL_CANCEL -> docker.cancel(codec.body(frame, DockerPullCancel.class));
            case DOCKER_IMAGE_REMOVE_REQUEST -> docker.removeImage(codec.body(frame, DockerImageRemoveRequest.class));
            case DOCKER_LIST_REQUEST -> docker.list(codec.body(frame, DockerListRequest.class));
            case DOCKER_LOG_OPEN -> docker.openLog(codec.body(frame, DockerLogOpen.class));
            case DOCKER_LOG_CANCEL -> docker.cancelLog(codec.body(frame, DockerLogCancel.class));
            case DOCKER_EXEC_OPEN -> docker.openExec(codec.body(frame, DockerExecOpen.class));
            case DOCKER_EXEC_INPUT -> docker.inputExec(codec.body(frame, DockerExecInput.class));
            case DOCKER_EXEC_CLOSE -> docker.closeExec(codec.body(frame, DockerExecClose.class));
            case DOCKER_EXEC_CANCEL -> docker.cancelExec(codec.body(frame, DockerExecCancel.class));
            default -> throw new IllegalStateException("not a docker frame: " + frame.type());
        }
    }

    private void handleSwarm(DecodedFrame frame) {
        switch (frame.type()) {
            case SWARM_LIST_REQUEST -> swarm.list(codec.body(frame, SwarmListRequest.class));
            case SWARM_SERVICE_ACTION_REQUEST -> swarm.change(codec.body(frame, SwarmServiceActionRequest.class));
            case SWARM_SERVICE_UPSERT_REQUEST -> swarm.upsert(codec.body(frame, SwarmServiceUpsertRequest.class));
            case SWARM_LOG_OPEN -> swarm.openLog(codec.body(frame, SwarmLogOpen.class));
            case SWARM_LOG_CANCEL -> swarm.cancelLog(codec.body(frame, DockerLogCancel.class));
            default -> throw new IllegalStateException("not a swarm frame: " + frame.type());
        }
    }

    private void handleBuild(DecodedFrame frame) {
        switch (frame.type()) {
            case BUILD_OPEN -> build.open(codec.body(frame, BuildOpen.class));
            case DOCKER_BUILD_OPEN -> build.openDocker(codec.body(frame, DockerBuildOpen.class));
            case SVN_BUILD_OPEN -> build.openSvn(codec.body(frame, SvnBuildOpen.class));
            case SVN_INFO_REQUEST -> build.info(codec.body(frame, SvnInfoRequest.class));
            case BUILD_CANCEL -> build.cancel(codec.body(frame, BuildCancel.class));
            default -> throw new IllegalStateException("not a build frame: " + frame.type());
        }
    }

    private void handleService(DecodedFrame frame) {
        switch (frame.type()) {
            case SERVICE_DEFINITION ->
                commands.submit(() -> services.definition(codec.body(frame, ServiceDefinitionFrame.class)));
            case SERVICE_DESIRED_STATE ->
                commands.submit(() -> services.desired(codec.body(frame, ServiceDesiredStateFrame.class)));
            case SERVICE_LOG_REQUEST ->
                commands.submit(() -> services.logRequest(codec.body(frame, ServiceLogRequest.class)));
            case SERVICE_SNAPSHOT ->
                commands.submit(() -> services.snapshot(codec.body(frame, ServiceSnapshotFrame.class)));
            default -> throw new IllegalStateException("not a service frame: " + frame.type());
        }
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
        sender.send(MsgType.NODE_METRICS, metrics);
    }

    /**
     * Reports what this machine is still running, including nothing. Sent after the handshake and after each
     * heartbeat: the empty list is a fact the control plane can only learn if it is said out loud, and a
     * process the platform has already written off is otherwise invisible to it.
     */
    void stageActivity() {
        List<StageActivityEntry> stages = new ArrayList<>();
        StageActivityEntry build = this.build.activity();
        if (build != null) {
            stages.add(build);
        }
        for (String commandId : running) {
            CommandAbort stop = commandStops.get(commandId);
            stages.add(
                    stop == null
                            ? StageActivityEntry.of(StageActivityKind.SCRIPT, commandId)
                            : new StageActivityEntry(
                                    StageActivityKind.SCRIPT,
                                    commandId,
                                    stop.runId(),
                                    stop.stageRunId(),
                                    stop.attempt(),
                                    stop.ackToken()));
        }
        sender.send(MsgType.STAGE_ACTIVITY, new StageActivity(UUID.randomUUID().toString(), stages));
    }

    /**
     * The platform's confirmation of one report. It carries nothing this machine has to act on - a stop
     * requested there arrives as the cancel frame it already knows - so it is read for the log only. A lost
     * ack costs one interval; the next report repeats the same facts.
     */
    private void activityAck(StageActivityAck ack) {
        LOG.log(
                System.Logger.Level.DEBUG,
                "stage activity {0} read: {1} reported, {2} known, idle={3}, stops={4}",
                ack.activityId(),
                ack.reported(),
                ack.confirmed(),
                ack.idle(),
                ack.stopRequested().size());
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
                        running.stream().sorted().toList(),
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

    /**
     * The one dispatch shape. The command id, the result frame and the refusal frame are unchanged from the
     * earlier protocol, so the control plane needs no new answer handling - only one way to ask.
     */
    private void runV2(com.lightningpom.protocol.CommandExecutionSpec spec) {
        runCommand(spec.commandId(), () -> runner.run(spec, output -> sender.send(MsgType.COMMAND_OUTPUT, output)));
    }

    private void runCommand(String commandId, Supplier<CommandResult> execution) {
        if (!commandPermits.tryAcquire()) {
            // The ceiling is this machine's own setting, never the control plane's. A refusal is an answer:
            // the run row says the machine was at capacity instead of waiting out its deadline.
            sender.send(
                    MsgType.COMMAND_REFUSED,
                    new CommandRefused(
                            commandId,
                            "RATE_LIMITED",
                            "command",
                            "the agent already runs its maximum number of concurrent commands"));
            return;
        }
        running.add(commandId);
        try {
            CommandResult result = execution.get();
            sender.send(MsgType.COMMAND_RESULT, result);
            CommandAbort stop = commandStops.get(commandId);
            if (stop != null && stop.ackRequired()) {
                sendCommandExitAck(
                        stop,
                        Boolean.TRUE.equals(commandAbortConfirmed.get(commandId))
                                ? StageExitResult.EXITED
                                : StageExitResult.TIMEOUT);
            }
        } catch (CommandRefusedException refused) {
            // A refusal is an answer, not a failure to answer: the machine decided not to run this, and
            // the operator is owed that decision rather than a deadline running out. The frame carries the
            // reason, so the run row can say "the machine's policy refused it" instead of "it timed out".
            sender.send(
                    MsgType.COMMAND_REFUSED,
                    new CommandRefused(commandId, refused.code(), refused.field(), refused.getMessage()));
        } catch (RuntimeException e) {
            // The control plane's own deadline covers a result that never arrives, but this machine
            // still owes the operator the one fact that survives the missing result: which command
            // died here. Failure words never enter the wire frame, so the log line is where they live.
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "command " + commandId
                            + " failed before a result could be sent: "
                            + e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } finally {
            // Removed even when the result could not be sent: the command really stopped running, and a set
            // that kept it would tell the control plane a process is alive on this machine after it is gone.
            running.remove(commandId);
            commandStops.remove(commandId);
            commandAbortConfirmed.remove(commandId);
            commandPermits.release();
        }
    }

    /**
     * The command ceiling is local configuration: a peer cannot raise it, and a deployment that needs more
     * concurrent work says so on the machine itself. Invalid values fall back to the conventional limit rather
     * than starting an agent that refuses every command.
     */
    private static int configuredMaxConcurrentCommands() {
        String raw = System.getProperty(
                "lightningpom.agent.command.max-concurrent",
                System.getenv().getOrDefault("LIGHTNINGPOM_AGENT_COMMAND_MAX_CONCURRENT", "8"));
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : 8;
        } catch (NumberFormatException invalid) {
            return 8;
        }
    }

    private void sendCommandExitAck(CommandAbort abort, StageExitResult result) {
        sender.send(
                MsgType.STAGE_EXIT_ACK,
                new StageExitAck(
                        abort.runId(),
                        abort.stageRunId(),
                        abort.attempt(),
                        abort.ackToken(),
                        null,
                        null,
                        null,
                        result == StageExitResult.EXITED || result == StageExitResult.ALREADY_EXITED,
                        result));
    }

    /**
     * Routes a push frame to the upgrade receiver when it belongs to an upgrade (the reserved root on the open,
     * a pre-registered transfer id on the chunks and close), and to the tenant file face otherwise. The split is
     * what keeps an upgrade package out of the roots an operator exposed and out of the transfer ledger.
     */
    private void routePush(DecodedFrame frame) {
        Object body = codec.body(frame, bodyTypeFor(frame.type()));
        if (upgrade != null) {
            boolean mine = switch (frame.type()) {
                case FILE_OPEN -> upgrade.isUpgradeRoot(((FileOpen) body).rootId());
                case FILE_CHUNK -> upgrade.ownsTransfer(((FileChunk) body).transferId());
                case FILE_CLOSE -> upgrade.ownsTransfer(((FileClose) body).transferId());
                default -> false;
            };
            if (mine) {
                upgrade.handleTransfer(frame.type(), body);
                return;
            }
        }
        files.receives().handle(frame.type(), body, sender::send);
    }

    private static Class<?> pullBodyTypeFor(MsgType type) {
        return switch (type) {
            case FILE_PULL_REQUEST -> FilePullRequest.class;
            case FILE_ACK -> FileAck.class;
            case FILE_FINISHED -> FileFinished.class;
            default -> throw new IllegalArgumentException(type + " is not a pull frame");
        };
    }

    private static Class<?> bodyTypeFor(MsgType type) {
        return switch (type) {
            case FILE_OPEN -> FileOpen.class;
            case FILE_CHUNK -> FileChunk.class;
            case FILE_CLOSE -> FileClose.class;
            default -> throw new IllegalArgumentException(type + " is not a push frame");
        };
    }
}
