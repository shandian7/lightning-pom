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
package com.lightningpom.agent;

import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.AgentSessionRejectedException;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.session.SessionPaths;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;

/**
 * Trades the one-time enrollment code for an agent row, over HTTP, before the first WebSocket handshake.
 *
 * <p>This is the step the shipped agent used not to have. The control plane could mint a code and could register
 * a key against it — both tested, both wired — and nothing in the delivered binary connected the two, so a real
 * machine could not join a tenant without somebody calling the use case on its behalf. Contract tests did exactly
 * that, in-process, which is how the gap stayed invisible.
 *
 * <p>Two details are deliberate. The success is recorded by {@link AgentKeyStore}, next to the key pair it belongs
 * to, because the code can be spent once and re-presenting it on the next restart would be refused for a reason
 * that looks like an attack. And the agent does not read the returned id at all: its identity is the key pair,
 * which is what the handshake signs with, so the number the row is filed under is the control plane's business.
 * The agent package is also not allowed to touch {@code Files} — a gate that exists to keep
 * peer-supplied paths behind {@code FileRoots} — and disk state about the machine's own identity belongs in the
 * credential module regardless.
 */
/**
 * The one-time-code-to-roster-row trade, shared by the agent's door and the runner's: the
 * HTTP shape, the classify table and the success marker live here once, because two implementations of
 * the same request is how one of them silently stops matching the contract.
 */
public class AgentEnrollment {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.enroll");

    private AgentEnrollment() {}

    /**
     * What the daemon should do next. A refused code is a configuration fact that reconnecting cannot fix;
     * a server-side or rate-limit answer is a transient one that a later attempt can. Collapsing both into
     * "false" used to make a single 503 kill the process on a machine nobody could log into.
     */
    public enum Outcome {
        READY,
        RETRY,
        RECONCILE,
        FATAL
    }

    /** Classified here rather than inside the HTTP call, so the decision has a unit test of its own. */
    static Outcome classify(int status) {
        if (status == 201) {
            return Outcome.READY;
        }
        if (status == 401) {
            return Outcome.RECONCILE;
        }
        if (status == 429 || status >= 500) {
            return Outcome.RETRY;
        }
        return Outcome.FATAL;
    }

    /**
     * @return READY when the machine may go on to handshake, RETRY when a transient answer or an outage
     *         should be retried with backoff, FATAL when no retry can help — a refused code is a
     *         configuration problem, not a network one
     */
    static Outcome ensureEnrolled(AgentSettings settings, AgentKeyStore.AgentIdentity identity) {
        return ensureEnrolled(
                settings.controlPlane(),
                settings.dataDirectory(),
                settings.enrollmentCode(),
                SessionPaths.AGENT_ENROLLMENT,
                "agentVersion",
                AgentSessionClient.agentVersion(),
                settings.agentName(),
                identity);
    }

    /**
     * The same enrollment for a build runner: the same code store, the same classify, its own
     * endpoint and its own version field — the endpoint is what tells the control plane which kind of
     * machine is joining, and the body field is what its controller reads.
     *
     * @return READY when the machine may go on to handshake, RETRY when a transient answer or an outage
     *         should be retried with backoff, FATAL when no retry can help
     */
    public static Outcome ensureRunnerEnrolled(
            URI controlPlane,
            Path dataDirectory,
            String code,
            AgentKeyStore.AgentIdentity identity,
            String runnerVersion,
            String runnerName) {
        return ensureEnrolled(
                controlPlane,
                dataDirectory,
                code,
                SessionPaths.RUNNER_ENROLLMENT,
                "runnerVersion",
                runnerVersion,
                runnerName,
                identity);
    }

    private static Outcome ensureEnrolled(
            URI controlPlane,
            Path dataDirectory,
            String code,
            String enrollmentPath,
            String versionField,
            String versionValue,
            String machineName,
            AgentKeyStore.AgentIdentity identity) {
        AgentKeyStore keys = new AgentKeyStore(dataDirectory);
        if (keys.isEnrolled(identity)) {
            return Outcome.READY;
        }
        if (code == null) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "no " + AgentSettings.ENROLLMENT_CODE_OPTION
                            + " given: this machine can only connect if its key is already registered as "
                            + machineName);
            return Outcome.READY;
        }

        try {
            int status = post(controlPlane, enrollmentPath, versionField, versionValue, code, identity);
            Outcome outcome = classify(status);
            if (outcome == Outcome.READY) {
                try {
                    keys.markEnrolled(identity);
                } catch (IOException markerFailed) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            () -> "the control plane enrolled " + machineName
                                    + " but the local marker could not be written; the signed handshake will"
                                    + " reconcile it on the next start",
                            markerFailed);
                }
                LOG.log(System.Logger.Level.INFO, () -> "enrolled as " + machineName);
            } else if (outcome == Outcome.RECONCILE) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        () -> "the enrollment code was refused; checking whether this key is already enrolled for "
                                + machineName);
            } else if (outcome == Outcome.RETRY) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        () -> "the control plane answered enrollment with HTTP "
                                + status + "; the code has not been accepted, retrying with backoff for "
                                + machineName);
            } else {
                LOG.log(
                        System.Logger.Level.ERROR,
                        () -> "the control plane rejected the enrollment request"
                                + " with HTTP " + status + "; check " + AgentSettings.ENROLLMENT_CODE_OPTION
                                + " and --name");
            }
            return outcome;
        } catch (IOException unreachable) {
            // Treated as "not enrolled yet", which is true: the next handshake attempt will fail too and the
            // daemon's backoff will bring it round. Dying here would turn a control plane outage into an agent
            // that has to be restarted by hand.
            //
            // The URL is part of the sentence because the failure alone is not: measured on the shipped jar, a
            // refused connection arrives as ConnectException -> ConnectException -> ClosedChannelException with
            // a null message at every level, so nothing below this line can tell an operator which host they
            // mis-typed in --server.
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "cannot reach the control plane at " + enrollmentUri(controlPlane, enrollmentPath)
                            + " to enroll: " + describe(unreachable));
            return Outcome.RETRY;
        } catch (InterruptedException stalled) {
            Thread.currentThread().interrupt();
            return Outcome.FATAL;
        }
    }

    /**
     * A 401 may mean the response to a successful enrollment was lost. The existing key proves whether the
     * control plane already knows it; a public key or the HTTP status alone never does.
     */
    public static Outcome reconcile(
            AgentSessionClient client, Path dataDirectory, AgentKeyStore.AgentIdentity identity, String machineName) {
        return reconcile(timeout -> client.connect(timeout), dataDirectory, identity, machineName);
    }

    static Outcome reconcile(
            SessionProbe probe, Path dataDirectory, AgentKeyStore.AgentIdentity identity, String machineName) {
        try {
            probe.connect(Duration.ofSeconds(15));
            try {
                new AgentKeyStore(dataDirectory).markEnrolled(identity);
            } catch (IOException markerFailed) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        () -> "signed reconciliation succeeded for " + machineName
                                + " but the local marker could not be written",
                        markerFailed);
            }
            return Outcome.READY;
        } catch (AgentSessionRejectedException rejected) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    () -> "this key is not an active enrolled identity for " + machineName + ": "
                            + rejected.getMessage());
            return Outcome.FATAL;
        } catch (IllegalStateException | CompletionException unreachable) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "cannot reconcile enrollment for " + machineName + " yet: " + unreachable.getMessage());
            return Outcome.RETRY;
        }
    }

    interface SessionProbe {
        HelloAck connect(Duration timeout);
    }

    private static int post(
            URI controlPlane,
            String enrollmentPath,
            String versionField,
            String versionValue,
            String code,
            AgentKeyStore.AgentIdentity identity)
            throws IOException, InterruptedException {
        String body = "{\"code\":\"" + escape(code)
                + "\",\"publicKey\":\"" + identity.publicKey().toHex()
                + "\",\"" + versionField + "\":\"" + versionValue + "\"}";

        try (HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            return client.send(
                            HttpRequest.newBuilder(enrollmentUri(controlPlane, enrollmentPath))
                                    .timeout(Duration.ofSeconds(15))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                                    .build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }

    /**
     * The agent speaks one URL to the control plane — {@code ws://} or {@code wss://} — and enrollment is plain
     * HTTP on the same host and port. Deriving it here keeps that a single fact instead of a second option an
     * operator has to get right.
     */
    static URI enrollmentUri(URI controlPlane) {
        return enrollmentUri(controlPlane, SessionPaths.AGENT_ENROLLMENT);
    }

    /** The same derivation with the joining machine's own door: agent and runner paths differ by one segment. */
    public static URI enrollmentUri(URI controlPlane, String enrollmentPath) {
        String scheme = "wss".equals(controlPlane.getScheme()) ? "https" : "http";
        String path = controlPlane.getPath() == null ? "" : controlPlane.getPath();
        if (path.endsWith(SessionPaths.AGENT_SESSION)) {
            path = path.substring(0, path.length() - SessionPaths.AGENT_SESSION.length());
        }
        return URI.create(scheme + "://" + controlPlane.getAuthority() + path + enrollmentPath);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * What to name a failure that the exception itself may not describe.
     *
     * <p>This exists because printing {@code getMessage()} produced "…to enroll: null" on the shipped jar: a
     * refused connection arrives here as {@code ConnectException -> ConnectException -> ClosedChannelException}
     * with a null message at every level, so there is nothing to borrow and the type name is the most honest
     * thing available. Where a message does exist it wins, and a blank one is treated as absent because a
     * space is not a reason. The call site adds the part an operator can act on — which endpoint was dialled.
     */
    static String describe(IOException failure) {
        String message = failure.getMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        Throwable cause = failure.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return cause.getMessage();
        }
        return failure.getClass().getName();
    }
}
