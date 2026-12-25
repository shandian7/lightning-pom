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
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.InvalidFrameException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * The connection lifecycle of one outbound agent session: dial, HELLO, signed challenge, acknowledgement, the
 * reconnect loop around it, the fragment buffer between sockets, and the close path.
 *
 * <p>The agent only ever dials out, so a machine behind NAT or a firewall needs no inbound rule, and the control
 * plane never holds an address it must reach. Reconnecting needs no re-enrollment: identity is the key pair, so
 * the control plane resolves the same agent row on every attempt.
 *
 * <p>The fragment buffer is the part that must not be shared with the codec. The appender is whichever socket is
 * currently open, and replacing a socket does not retire its listener atomically: a reconnect clears the buffer on
 * the supervisory thread while a dying session's listener can still be delivering text. The lock around the buffer
 * and the identity fence inside it are what stop a stale tail from corrupting the replacement's first frame - and
 * the fence is why a frame owed by a superseded socket gets no answer on the session that replaced it.
 */
final class AgentSessionLifecycle {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private final URI endpoint;
    private final String agentName;
    private final OpaqueBytes publicKey;
    private final AgentFileRoles files;
    private final DockerDaemon docker;
    private final DockerSwarmDaemon swarm;
    private final BuildDaemon build;
    private final Consumer<String> warningSink;
    private final Consumer<String> recoverySink;
    private final HttpClient http = HttpClient.newHttpClient();
    private final AgentFrameSender sender;
    private final AgentFrameDispatcher dispatcher;

    private volatile WebSocket socket;
    private volatile CompletableFuture<HelloAck> ready = new CompletableFuture<>();
    private volatile CompletableFuture<Void> sessionEnd = new CompletableFuture<>();
    private final StringBuilder fragment = new StringBuilder();

    /**
     * Serializes every touch of {@link #fragment}. Never held while the dispatcher runs, so it never nests inside
     * the send lock. See the class note for the identity fence it pairs with.
     */
    private final Object fragmentLock = new Object();

    AgentSessionLifecycle(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            DockerSwarmDaemon swarm,
            BuildDaemon build,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            Consumer<String> warningSink,
            Consumer<String> recoverySink) {
        this(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                swarm,
                build,
                serviceLogs,
                serviceState,
                upgradeConfig,
                warningSink,
                recoverySink,
                com.lightningpom.agent.exec.ExecutionPolicy.shadowing(
                        com.lightningpom.agent.exec.ExecRoots.disabled(),
                        com.lightningpom.agent.exec.ExecutionEnvironment.baseline(),
                        Clock.systemUTC().instant().plus(Duration.ofDays(30))));
    }

    AgentSessionLifecycle(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            DockerSwarmDaemon swarm,
            BuildDaemon build,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            Consumer<String> warningSink,
            Consumer<String> recoverySink,
            com.lightningpom.agent.exec.ExecutionPolicy policy) {
        this.endpoint = endpoint;
        this.agentName = agentName;
        this.publicKey = publicKey;
        this.files = files;
        this.docker = docker;
        this.swarm = swarm;
        this.build = build;
        this.warningSink = warningSink;
        this.recoverySink = recoverySink;
        this.sender = new AgentFrameSender(this::currentSocket, this::handshakeAcknowledged);
        this.dispatcher = new AgentFrameDispatcher(
                privateKey,
                files,
                docker,
                swarm,
                build,
                sender,
                serviceLogs,
                serviceState,
                upgradeConfig,
                this::acknowledge,
                this::reject,
                policy);
    }

    /**
     * Opens the session once and returns after the control plane accepted the signed challenge.
     */
    HelloAck connect(Duration attemptTimeout) {
        return openOnce(attemptTimeout);
    }

    /**
     * Opens the session, retrying with backoff. Reconnecting needs no re-enrollment: identity is the
     * key pair, so the control plane resolves the same agent row on every attempt.
     */
    HelloAck connect(Duration attemptTimeout, int maxAttempts, ReconnectPolicy policy) {
        RuntimeException lastFailure = null;
        HandshakeFailureNotice notice =
                new HandshakeFailureNotice(endpoint, policy.ceiling(), warningSink, recoverySink);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("interrupted while opening the agent session", lastFailure);
            }
            HelloAck ack;
            try {
                ack = openOnce(attemptTimeout);
            } catch (AgentSessionRejectedException rejected) {
                throw rejected;
            } catch (RuntimeException e) {
                lastFailure = e;
                if (attempt == maxAttempts) {
                    break;
                }
                Duration delay = policy.nextDelay();
                notice.failed(e, delay);
                sleep(delay);
                continue;
            }
            // Outside the guarded region on purpose: the catch means "retry", and a notice sink that throws
            // must not discard a session the control plane has already acknowledged.
            notice.succeeded();
            policy.resetOnSuccess();
            return ack;
        }
        throw new IllegalStateException("agent session failed to open after " + maxAttempts + " attempts", lastFailure);
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during reconnect backoff", e);
        }
    }

    private HelloAck openOnce(Duration attemptTimeout) {
        WebSocket previous = socket;
        CompletableFuture<HelloAck> attemptReady = new CompletableFuture<>();
        CompletableFuture<Void> attemptEnd = new CompletableFuture<>();
        ready = attemptReady;
        sessionEnd = attemptEnd;
        // The session this replaces may still owe a partial frame. Drop the field first, so any
        // delivery from the old socket fails the identity fence in onText from this instant, then
        // clear the leftover partial under the lock that listener appends under: a stale tail must
        // neither corrupt the buffer mid-append nor ride along into the next session's first frame.
        socket = null;
        synchronized (fragmentLock) {
            fragment.setLength(0);
        }
        if (previous != null) {
            // Dropping the field is not closing the socket: one that completed its upgrade but never
            // answered HELLO stays open and referenced by the HttpClient, so every attempt would leak one.
            previous.abort();
            // Its listener is stale from here, so the handles it owed are closed here instead — before the
            // new session can open any of its own, which a late callback would otherwise close too.
            files.sessionEnded();
            dispatcher.sessionEnded();
        }
        socket = http.newWebSocketBuilder()
                .connectTimeout(attemptTimeout)
                .buildAsync(endpoint, new Adapter(attemptReady, attemptEnd))
                .join();
        // HELLO has to be the first frame: the server cannot know who is calling until it is sent.
        sender.send(
                MsgType.HELLO,
                new Hello(
                        ProtocolVersion.CURRENT,
                        agentName,
                        publicKey,
                        AgentSessionClient.agentVersion(),
                        capabilities()));

        HelloAck ack;
        try {
            ack = attemptReady.get(attemptTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while opening the agent session", e);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof AgentSessionRejectedException rejected) {
                throw rejected;
            }
            throw new IllegalStateException("agent session was not acknowledged", failed);
        } catch (TimeoutException e) {
            throw new IllegalStateException("agent session was not acknowledged", e);
        }

        // A command may have been dispatched before this side registered its acknowledgement. The
        // listener never blocks, so those results were queued and are flushed here, on the caller's
        // thread and under the same lock as any later send, so ordering cannot invert.
        sender.flushOutbox();
        // A transfer that died with the previous session left its partial behind on purpose, and its
        // expiry is the only deadline anybody agreed to. Collected here rather than on a timer: this runs
        // on every reconnect, which is how an agent that restarts daily still gets swept.
        files.sweepExpired(Instant.now());
        return ack;
    }

    /** Returns the acknowledgement of the current attempt, or null while one is still awaited. */
    HelloAck acknowledged() {
        return ready.getNow(null);
    }

    /** Sends one heartbeat through the dispatcher and waits for its echo. */
    Heartbeat heartbeat(long uptimeMillis) {
        return dispatcher.heartbeat(uptimeMillis);
    }

    void nodeMetrics(NodeMetrics metrics) {
        dispatcher.nodeMetrics(metrics);
    }

    /**
     * Reports what this machine is still running, including nothing. The first report goes right after the
     * handshake - that is the reconnect moment the control plane reconciles against - and the daemon repeats
     * it on every beat.
     */
    void stageActivity() {
        dispatcher.stageActivity();
    }

    /**
     * Returns once this session is over, however it ended: the control plane closed it, the network
     * dropped, or the transport failed. A supervisor waits on this instead of guessing liveness.
     */
    void awaitSessionEnd() {
        try {
            sessionEnd.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException bestEffortFailure) {
            // A failed transport is still an ended session; the supervisor reconnects either way.

            System.getLogger(AgentSessionLifecycle.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** Closes the session: stops the command executor, fails a heartbeat waiter, then closes the transport. */
    void close() {
        dispatcher.close();
        WebSocket current = socket;
        if (current != null) {
            try {
                current.sendClose(WebSocket.NORMAL_CLOSURE, "done").join();
            } catch (RuntimeException _) {
                current.abort();
            }
        }
    }

    private WebSocket currentSocket() {
        return socket;
    }

    private boolean handshakeAcknowledged() {
        return ready.isDone();
    }

    private void acknowledge(HelloAck ack) {
        ready.complete(ack);
        // A restart after an upgrade may carry the helper's own outcome; report it once the session is live.
        dispatcher.reportPendingUpgrade();
        // The reconnect report: the control plane learns what survived the socket, including "nothing did".
        try {
            dispatcher.stageActivity();
        } catch (RuntimeException e) {
            // A socket that cannot carry this frame is already on its way out; the next beat repeats the
            // report rather than the handshake failing over an advisory one.
            LOG.log(System.Logger.Level.DEBUG, "stage activity report after handshake failed", e);
        }
    }

    private void reject(String payload) {
        ready.completeExceptionally(new AgentSessionRejectedException(payload));
    }

    /**
     * What this agent will actually do, announced before any request is made. A capability is a promise about
     * code that exists, so {@code files} appears only when roots are configured: the control plane refuses a
     * transfer to a peer that did not advertise it, which is the difference between a rejection at the open
     * and a half-written file discovered later. {@code docker} follows the same rule from the other side: it
     * appears only when the startup probe actually reached the local engine, so a machine without Docker keeps
     * working and never claims otherwise.
     */
    private List<String> capabilities() {
        List<String> advertised = new ArrayList<>(
                List.of("exec", "heartbeat", "command-abort", "running-commands", "stage-activity", "process.run"));
        if (files.advertisesFiles()) {
            advertised.add("files");
            advertised.add("transfer-reconcile");
        }
        if (docker != null) {
            advertised.add("docker");
        }
        if (swarm != null) {
            // A second promise: this agent knows the Swarm frames, so a Swarm request is not sent into the
            // quiet of an agent that would ignore the code and leave the operator waiting for a timeout.
            // It says nothing about this machine being a Swarm manager - that is the engine's answer to give,
            // and a worker answers SWARM_UNAVAILABLE.
            advertised.add("docker.swarm");
        }
        if (build != null) {
            advertised.add("build");
            if (build.supportsDocker()) {
                // A container build is a second promise: the machine can clone (build) and its engine answered
                // the startup probe (build.docker). A runner without Docker keeps advertising build only.
                advertised.add("build.docker");
            }
            if (build.supportsSvn()) {
                // Same rule for the system svn client: the startup probe is the only evidence that build.svn
                // is a promise and not a jar on the classpath.
                advertised.add("build.svn");
            }
        }
        if (dispatcher.advertisesUpgrade()) {
            // A local anchor is configured and staging is writable: this machine can verify and install a
            // signed package. An agent without the key never claims it, so an offer is refused at the open.
            advertised.add("agent.upgrade");
        }
        if (dispatcher.advertisesExecPolicy()) {
            // Local roots and an enforcing policy are both in place: the machine can be sent a root-scoped
            // dispatch and will refuse anything outside what the operator declared. Until then the control
            // plane refuses the dispatch by name rather than assuming a boundary the machine never stated.
            advertised.add("exec.policy");
        }
        return List.copyOf(advertised);
    }

    private final class Adapter implements WebSocket.Listener {

        /**
         * The futures of the attempt this listener belongs to, captured rather than read from the outer
         * fields: those are replaced on every reconnect, so a socket that outlives its attempt would
         * otherwise fail the <em>next</em> handshake with its own reason, or complete the live session's end
         * and make the daemon tear down a healthy session.
         */
        private final CompletableFuture<HelloAck> attemptReady;

        private final CompletableFuture<Void> attemptEnd;

        Adapter(CompletableFuture<HelloAck> attemptReady, CompletableFuture<Void> attemptEnd) {
            this.attemptReady = attemptReady;
            this.attemptEnd = attemptEnd;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            // Registered here, not only at openOnce's buildAsync join: onOpen precedes onText for the
            // same socket, so the identity fence below never drops a frame from the socket this
            // listener belongs to, however the handshake completion races the join() return - and the
            // fence no longer leans on the server holding its silence until HELLO is sent.
            socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            String payload = null;
            synchronized (fragmentLock) {
                if (webSocket == socket) {
                    fragment.append(data);
                    if (last) {
                        payload = fragment.toString();
                        fragment.setLength(0);
                    }
                }
            }
            if (payload != null) {
                try {
                    dispatcher.handle(payload);
                } catch (InvalidFrameException dropped) {
                    // A frame we cannot read is the server's problem to report; ignore it here rather
                    // than killing the socket from inside its own listener. It is logged because a
                    // silently dropped frame is otherwise invisible on this side: an unknown nested enum
                    // value from a newer minor arrives exactly here, and the operator needs the sentence.
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "dropped an unreadable frame and kept the session: " + dropped.getMessage());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (attemptEnd == sessionEnd) {
                // Open transfers lose their peer, not their bytes: handles close, partials stay for a resume.
                // Only the current attempt may do this — the file state is shared, so a stale socket closing
                // handles here would close the live session's transfers.
                files.sessionEnded();
                // The log stream belongs to this socket's session for the same reason: a stale socket closing
                // must not stop the stream the replacement opened.
                dispatcher.sessionEnded();
            }
            attemptReady.completeExceptionally(
                    statusCode == 1008
                            ? new AgentSessionRejectedException("session closed before acknowledgement: " + reason)
                            : new IllegalStateException("session closed before acknowledgement: " + reason));
            attemptEnd.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (attemptEnd == sessionEnd) {
                // An error is an attempt ending even when no close frame follows; a log stream reading through
                // the dead socket would otherwise keep spending its send deadline on frames nobody can receive.
                dispatcher.sessionEnded();
            }
            attemptReady.completeExceptionally(error);
            attemptEnd.completeExceptionally(error);
        }
    }
}
