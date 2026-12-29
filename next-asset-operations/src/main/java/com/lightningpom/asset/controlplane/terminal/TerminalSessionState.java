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
package com.lightningpom.asset.controlplane.terminal;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.InvalidKeyMaterialException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.web.socket.WebSocketSession;

/**
 * One live terminal's state machine: the SSH session, its audit pair, the idle/max deadlines and the one
 * terminal every listener gets.
 *
 * <p>Extracted from {@link TerminalWebSocketHandler}, which keeps the socket lifecycle, the tenant-status cache
 * and the three virtual-thread acquisitions ({@code start} plus the two pumps). The handler is the host: the
 * state asks it to send frames, append the audit events and start threads, so those anchors stay in the file
 * their inventories name.
 */
final class TerminalSessionState {

    private final TerminalWebSocketHandler host;
    private final Principal caller;
    private final Asset asset;
    private final WebSocketSession session;
    private final WebSocketSession outbound;
    /** The session that asked for the ticket, or null for a ticket issued before V40. */
    private final String sessionDigest;

    private final AssetSecretCipher cipher;
    private final SessionRegistry sessions;
    private final Duration idleTimeout;
    private final Duration maxDuration;

    private final AtomicLong lastActivity = new AtomicLong(System.nanoTime());
    // The open audit runs inside this lock and may sleep in RetryingUnitOfWork's backoff; a monitor
    // would pin this virtual thread's carrier (JDK 21), so the state machine parks on a ReentrantLock.
    private final ReentrantLock lock = new ReentrantLock();
    private TerminalSession terminal;
    private Instant openedAt;
    private volatile boolean closed;
    private boolean openAudited;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    TerminalSessionState(
            TerminalWebSocketHandler host,
            Principal caller,
            Asset asset,
            WebSocketSession session,
            WebSocketSession outbound,
            String sessionDigest,
            AssetSecretCipher cipher,
            SessionRegistry sessions,
            Duration idleTimeout,
            Duration maxDuration) {
        this.host = host;
        this.caller = caller;
        this.asset = asset;
        this.session = session;
        this.outbound = outbound;
        this.sessionDigest = sessionDigest;
        this.cipher = cipher;
        this.sessions = sessions;
        this.idleTimeout = idleTimeout;
        this.maxDuration = maxDuration;
    }

    String sessionId() {
        return session.getId();
    }

    String userId() {
        return caller.id();
    }

    Asset asset() {
        return asset;
    }

    WebSocketSession outbound() {
        return outbound;
    }

    boolean isClosed() {
        return closed;
    }

    void touch() {
        lastActivity.set(System.nanoTime());
    }

    void run() {
        try {
            if (!openSession()) {
                return;
            }
            while (!closed) {
                if (stopIfDone()) {
                    return;
                }
            }
        } catch (AssetNotFoundException e) {
            fail("NOT_FOUND", e.getMessage());
        } catch (AssetUnreachableException e) {
            fail("ASSET_UNREACHABLE", e.getMessage());
        } catch (SshAuthFailedException e) {
            fail("SSH_AUTH_FAILED", e.getMessage());
        } catch (HostKeyChangedException e) {
            fail("HOST_KEY_CHANGED", e.getMessage());
        } catch (InvalidKeyMaterialException e) {
            fail("INVALID_REQUEST", e.getMessage());
        } catch (RuntimeException e) {
            fail("ASSET_UNREACHABLE", "the terminal session failed");
        } finally {
            close("closed");
        }
    }

    /**
     * Opens the SSH terminal, registers the audit event and starts the output pumps; false if already closed.
     * The newly opened terminal is either stored on this state (whose close() owns it) or closed here when the
     * socket vanished during the handshake.
     */
    @SuppressWarnings("PMD.CloseResource")
    private boolean openSession() {
        AssetCredentials credentials = cipher.open(asset.secret());
        TerminalSession opened = TerminalSession.open(asset, credentials, 80, 24);
        ReentrantLock held = lock;
        try {
            held.lock();
            if (closed) {
                // The WebSocket went away while the SSH handshake was in flight: close the PTY we
                // just acquired and leave no open event behind. The close path already released the
                // registry slot.
                opened.close();
                return false;
            }
            terminal = opened;
            openedAt = Instant.now();
            // Inside the lock so a close cannot slip between the open event and the flag that tells
            // close() there is something to close. Moving the append out would let a concurrent close
            // sequence its terminal.close before this terminal.open lands in the chain.
            Instant openedAtSnapshot = openedAt;
            String clientContext = host.clientContext(session);
            host.auditOpen(caller, asset, clientContext, openedAtSnapshot);
            openAudited = true;
        } finally {
            held.unlock();
        }
        send(outbound, Map.of("type", "ready"));
        host.startPumps(() -> pump(terminal.output()), () -> pump(terminal.errors()));
        return true;
    }

    /** Checks the terminal process, revoked session, suspended tenant and idle/max deadlines; exits when one fires. */
    private boolean stopIfDone() {
        if (terminal.waitForClose(Duration.ofSeconds(1))) {
            exitWith(terminal.exitCode(), "exit");
            return true;
        }
        // One indexed read a second, the same cost the request path pays per call. It is the only
        // thing that notices an eviction on this channel: the socket presents a ticket, not a cookie,
        // so without it a revoked operator kept a shell for the four-hour maximum.
        if (sessionDigest != null && !sessions.isLive(sessionDigest)) {
            exitWith(-1, "revoked");
            return true;
        }
        if (host.isTenantSuspended(caller.tenant())) {
            exitWith(-1, "tenant_suspended");
            return true;
        }
        Duration idle = Duration.ofNanos(System.nanoTime() - lastActivity.get());
        if (idle.compareTo(idleTimeout) > 0
                || Duration.between(openedAt, Instant.now()).compareTo(maxDuration) > 0) {
            exitWith(-1, "timeout");
            return true;
        }
        return false;
    }

    private void exitWith(Integer exitCode, String reason) {
        send(
                outbound,
                Map.of("type", "exit", "code", exitCode == null ? Integer.valueOf(-1) : exitCode, "reason", reason));
        close(reason);
    }

    private void pump(InputStream stream) {
        byte[] buffer = new byte[8192];
        IncrementalUtf8 decoder = new IncrementalUtf8();
        try (stream) {
            int read;
            while ((read = stream.read(buffer)) > 0) {
                String text = decoder.decode(buffer, read);
                if (!text.isEmpty()) {
                    send(outbound, Map.of("type", "output", "data", text));
                }
            }
            String rest = decoder.flush();
            if (!rest.isEmpty()) {
                send(outbound, Map.of("type", "output", "data", rest));
            }
        } catch (IOException bestEffortFailure) {
            // the channel closed underneath the reader; the wait loop reports the exit

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    // PMD.CloseResource: the terminal and its input stream are borrowed from this live state; closing either
    // would end the SSH session and is owned by close().
    @SuppressWarnings("PMD.CloseResource")
    void write(String data) {
        TerminalSession open = terminal;
        if (open == null) {
            return;
        }
        try {
            OutputStream input = open.input();
            input.write(data.getBytes(StandardCharsets.UTF_8));
            input.flush();
        } catch (IOException _) {
            fail("ASSET_UNREACHABLE", "the SSH channel is gone");
        }
    }

    // PMD.CloseResource: the terminal snapshot is borrowed; closing it is owned by close().
    @SuppressWarnings("PMD.CloseResource")
    void resize(int columns, int rows) {
        TerminalSession open = terminal;
        if (open == null) {
            return;
        }
        try {
            open.resize(columns, rows);
        } catch (IOException _) {
            fail("ASSET_UNREACHABLE", "the SSH channel is gone");
        }
    }

    void fail(String code, String message) {
        host.failStream(outbound, code, message);
        close("closed");
    }

    // PMD.CloseResource: the detached terminal snapshot is closed below before the audit/unregister finally;
    // PMD does not follow the conditional close after leaving the lock.
    @SuppressWarnings("PMD.CloseResource")
    void close(String reason) {
        TerminalSession toClose;
        boolean auditClose;
        Instant opened;
        String outcome;
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            outcome = reason;
            toClose = terminal;
            auditClose = openAudited;
            opened = openedAt;
        } finally {
            lock.unlock();
        }
        try {
            if (toClose != null) {
                toClose.close();
            }
        } finally {
            host.auditClose(caller, asset, durationSeconds(opened), outcome, auditClose);
            host.unregister(this, caller.tenant());
        }
    }

    private static long durationSeconds(Instant opened) {
        return opened == null
                ? 0
                : Math.max(0, Duration.between(opened, Instant.now()).toSeconds());
    }

    private void send(WebSocketSession session, Map<String, ?> frame) {
        host.send(session, frame);
    }
}
