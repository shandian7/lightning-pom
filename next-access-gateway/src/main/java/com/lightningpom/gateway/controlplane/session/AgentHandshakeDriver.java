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
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.web.socket.WebSocketSession;

/** HELLO admission, challenge issue, answer verification and session activation. */
final class AgentHandshakeDriver {

    private final AgentSessionHandler handler;
    private final AgentSessionLifecycle lifecycle;

    AgentHandshakeDriver(AgentSessionHandler handler, AgentSessionLifecycle lifecycle) {
        this.handler = handler;
        this.lifecycle = lifecycle;
    }

    void hello(WebSocketSession transport, DecodedFrame frame) {
        Hello hello = handler.codec.body(frame, Hello.class);
        if (!admitHello(transport, hello)) {
            return;
        }
        Optional<AgentRecord> known =
                handler.agents.findByPublicKey(hello.publicKey().toHex());
        if (known.isEmpty()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "no agent is enrolled with that key");
            return;
        }
        if (known.get().isRevoked()) {
            lifecycle.reject(
                    transport, ErrorCode.UNAUTHORIZED, "agent " + known.get().name() + " is revoked");
            return;
        }
        openHandshake(transport, hello, known.get());
    }

    /** Protocol, one-handshake-per-connection, stale-session sweep and the pending-handshake cap. */
    private boolean admitHello(WebSocketSession transport, Hello hello) {
        if (!ProtocolVersion.CURRENT.isCompatibleWith(hello.protocolVersion())) {
            lifecycle.reject(
                    transport,
                    ErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
                    "agent asks for " + hello.protocolVersion() + ", server speaks " + ProtocolVersion.CURRENT);
            return false;
        }
        if (handler.byTransport.containsKey(transport)) {
            // One handshake per connection. Without this, a peer that hellos in a loop takes a nonce out of
            // the store on every frame while never intending to answer any of them, which is the cheapest
            // possible way to keep the store saturated for everyone else.
            lifecycle.reject(transport, ErrorCode.INVALID_REQUEST, "this connection already has a handshake");
            return false;
        }
        retireHandshakesThatNeverAnswered();
        long waiting = handler.byTransport.values().stream()
                .filter(session -> !session.isAuthenticated())
                .count();
        if (waiting >= AgentSessionHandler.MAX_PENDING_HANDSHAKES) {
            lifecycle.reject(
                    transport,
                    ErrorCode.RATE_LIMITED,
                    waiting + " handshakes are already waiting for their answers; retry shortly");
            return false;
        }
        return true;
    }

    private void openHandshake(WebSocketSession transport, Hello hello, AgentRecord known) {
        AgentSession session = new AgentSession(handler.codec, UUID.randomUUID().toString(), known, transport);
        session.advertise(hello.capabilities());
        session.declareVersion(hello.agentVersion());

        Instant now = Instant.now();
        OpaqueBytes nonce = handler.nonces.issue(session.sessionId(), now);
        if (nonce == null) {
            // The store is full of challenges nobody redeemed. Answering with an error frame and closing
            // beats what an exception out of here did: an internal-error teardown with nothing to retry
            // on, for the machine that was innocent in all of this.
            session.sendError(ErrorCode.RATE_LIMITED, "the challenge store is saturated; hello again in a moment");
            session.closeQuietly();
            return;
        }
        long revocationEpoch = handler.agents.revocationEpoch(known.tenant(), known.id());
        Optional<AgentSessionRegistry.Registration> registration;
        try {
            registration = handler.registry.registerPending(
                    known.tenant(),
                    known.id(),
                    session.sessionId(),
                    handler.registry.ownerInstanceId(),
                    revocationEpoch,
                    now,
                    Duration.ofSeconds(AgentSessionHandler.PENDING_HANDSHAKE_TTL_SECONDS));
        } catch (RuntimeException _) {
            session.closeQuietly();
            lifecycle.reject(transport, ErrorCode.INTERNAL, "cannot register the agent session");
            return;
        }
        if (registration.isEmpty()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "agent enrollment changed during handshake");
            return;
        }
        session.route(registration.get().route());
        lifecycle.addPending(session);
        Optional<AgentRecord> stillActive = handler.agents.findById(known.tenant(), known.id());
        if (stillActive.isEmpty() || stillActive.get().isRevoked()) {
            lifecycle.cleanupSession(session);
            session.closeQuietly();
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "agent was revoked during handshake");
            return;
        }
        handler.byTransport.put(transport, session);
        session.challengeWith(nonce);
        session.send(
                MsgType.CHALLENGE,
                new Challenge(
                        session.sessionId(), nonce, now.getEpochSecond() + AgentSessionHandler.CHALLENGE_TTL_SECONDS));
    }

    /**
     * Closes the sessions that were challenged and never answered, and returns the connections they
     * squatted to the pool. Runs on the hello path rather than a timer: a fleet that is handshaking
     * normally sweeps for free, and the only load that would fill the pool with silent peers is the load
     * this sweep exists to undo.
     */
    private void retireHandshakesThatNeverAnswered() {
        Instant staleBefore = Instant.now().minusSeconds(AgentSessionHandler.PENDING_HANDSHAKE_TTL_SECONDS);
        for (Map.Entry<WebSocketSession, AgentSession> entry : handler.byTransport.entrySet()) {
            AgentSession session = entry.getValue();
            if (session.isAuthenticated() || session.createdAt().isAfter(staleBefore)) {
                continue;
            }
            if (handler.byTransport.remove(entry.getKey(), session)) {
                lifecycle.cleanupSession(session);
                session.closeQuietly();
            }
        }
    }

    void answer(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null) {
            lifecycle.reject(transport, ErrorCode.INVALID_REQUEST, "no handshake in progress");
            return;
        }
        if (!verifyAnswer(transport, session, frame)) {
            return;
        }
        if (!activateSession(transport, session)) {
            return;
        }
        session.send(
                MsgType.HELLO_ACK,
                new HelloAck(
                        ProtocolVersion.CURRENT,
                        session.sessionId(),
                        session.agent().id().toString(),
                        handler.heartbeatIntervalMillis));
    }

    /** Takes the single-use nonce and verifies the session-bound signature; a failure rejects the session. */
    private boolean verifyAnswer(WebSocketSession transport, AgentSession session, DecodedFrame frame) {
        OpaqueBytes nonce = session.takeOutstandingNonce();
        if (nonce == null) {
            if (session.isAuthenticated()) {
                session.sendError(ErrorCode.INVALID_REQUEST, "no challenge outstanding");
                return false;
            }
            lifecycle.rejectSession(session, ErrorCode.INVALID_REQUEST, "no challenge outstanding");
            return false;
        }
        ChallengeAnswer answer = handler.codec.body(frame, ChallengeAnswer.class);
        if (!answer.sessionId().equals(session.sessionId())) {
            lifecycle.rejectSession(session, ErrorCode.UNAUTHORIZED, "answer bound to another session");
            return false;
        }
        if (!handler.nonces.redeem(
                session.sessionId(), nonce, Instant.now(), AgentSessionHandler.CHALLENGE_TTL_SECONDS)) {
            lifecycle.rejectSession(session, ErrorCode.UNAUTHORIZED, "challenge expired or already used");
            return false;
        }
        boolean signatureOk = Ed25519.verify(
                OpaqueBytes.fromHex(session.agent().publicKey()),
                answer.signature(),
                Ed25519.signingInput(session.sessionId(), nonce));
        if (!signatureOk) {
            lifecycle.rejectSession(session, ErrorCode.UNAUTHORIZED, "signature does not match the enrolled key");
            return false;
        }
        return true;
    }

    /** Activates the verified session in the handler.registry, observes the reconnect and announces it to listeners. */
    private boolean activateSession(WebSocketSession transport, AgentSession session) {
        if (!session.tryActivate()) {
            lifecycle.rejectSession(session, ErrorCode.UNAUTHORIZED, "session closed before authentication completed");
            return false;
        }
        AgentSessionRegistry.Route route = session.route();
        Instant now = Instant.now();
        Instant leaseUntil = now.plusMillis(lifecycle.authenticatedIdleTimeoutMillis());
        boolean activated;
        try {
            activated = handler.registry.activate(
                    route.tenant(),
                    route.agent(),
                    route.sessionId(),
                    route.ownerInstanceId(),
                    route.generation(),
                    route.revocationEpoch(),
                    now,
                    session.helloVersion(),
                    session.reportsRunningCommands(),
                    leaseUntil);
        } catch (RuntimeException _) {
            lifecycle.cleanupSession(session);
            session.closeQuietly();
            lifecycle.reject(transport, ErrorCode.INTERNAL, "cannot activate the agent session");
            return false;
        }
        if (!activated) {
            lifecycle.cleanupSession(session);
            session.closeQuietly();
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "agent was revoked or its session was replaced");
            return false;
        }
        // The connection has proven who is behind it, so it earns the heartbeat-shaped window instead of the
        // handshake one: a verified agent is expected to keep beating, and a beat is what resets this clock.
        lifecycle.applyIdleTimeout(transport, lifecycle.authenticatedIdleTimeoutMillis());
        lifecycle.removePending(session);
        AgentSession previous = handler.byAgent.put(session.agent().id(), session);
        if (previous != null && previous != session) {
            lifecycle.cleanupSession(previous);
            previous.closeQuietly();
        }
        try {
            handler.upgradeReports.versionSeen(session.agent(), session.helloVersion());
        } catch (RuntimeException observationFailed) {
            handler.LOG.log(
                    System.Logger.Level.WARNING,
                    "authenticated agent version could not be observed",
                    observationFailed);
        }
        // The service domain catches up off the reader thread: re-delivering definitions waits for acks, and a
        // handshake that blocked on them would stall every frame behind it. No-op unless a listener is wired.
        handler.serviceListener.authenticated(
                session.agent().tenant(), session.agent().id());
        for (Consumer<AgentRecord> consumer : handler.agentReconnects) {
            try {
                consumer.accept(session.agent());
            } catch (RuntimeException reconciliationFailed) {
                handler.LOG.log(
                        System.Logger.Level.WARNING,
                        "authenticated agent domain reconciliation failed",
                        reconciliationFailed);
            }
        }
        return true;
    }
}
