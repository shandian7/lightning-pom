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
package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.security.Digests;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClientFactory;

/**
 * A short-lived pool of authenticated SSH connections, keyed by the asset and the credentials that opened them.
 *
 * <p>P-4: the file manager used to dial the host once per call, so browsing a directory and then reading a file
 * paid for two full handshakes. A connection now survives its call for a short idle window (default ten seconds)
 * and is leased again to the next request that names the same asset and the same secret. Everything the old
 * lifecycle guaranteed is still decided before a connection enters the pool: {@link MinaSshConnection#open} checks
 * the pinned host key inside the key verifier - before any credential is offered - and the pool key carries that
 * pinned fingerprint, so a connection accepted under one pin is never handed to a request that expects another.
 *
 * <p>The failure rule is "drop it, do not repair it": any transport error (or an operation that fails with an
 * {@link IOException} in its cause chain) invalidates the lease, and an invalidated connection is closed instead
 * of pooled. A pooled connection is also checked with {@link MinaSshConnection#isUsable()} on release and on
 * acquire, and evicted once its idle window passes. There is no background sweeper thread - expiry is collected
 * when the pool is next used or closed - because a timer per deployment would outlive the bean that owns it.
 *
 * <p>Bounds are deliberate. The pool keeps at most {@code maxIdlePerKey} connections per key and
 * {@code maxIdleTotal} overall; a deployment that never sees the same asset twice therefore pays one closed
 * connection per eviction, not an unbounded number of live sessions. The idle window is short because a stored
 * credential kept alive is the exact concern the old one-connection-per-call rule avoided; ten seconds is the
 * window in which an operator's next page read reuses the session, not a cache of the estate.
 *
 * <p>Owner: {@code MinaSftpFileGateway} closes the pool when the bean is destroyed. A connection still leased
 * while the pool closes is closed by its lease, not by the pool, so an in-flight request keeps the semantics it
 * started with.
 */
final class SftpSessionPool implements AutoCloseable {

    /** How long an idle connection may be reused; the window an operator's next page read falls inside. */
    static final Duration DEFAULT_IDLE_TTL = Duration.ofSeconds(10);

    static final int DEFAULT_MAX_IDLE_PER_KEY = 1;
    static final int DEFAULT_MAX_IDLE_TOTAL = 8;

    private final Duration idleTtl;
    private final int maxIdlePerKey;
    private final int maxIdleTotal;
    /** Idle connections by the asset and secret that opened them; guarded by {@code this}. */
    private final Map<SessionKey, Deque<IdleConnection>> idle = new HashMap<>();

    private boolean closed;

    SftpSessionPool() {
        this(DEFAULT_IDLE_TTL, DEFAULT_MAX_IDLE_PER_KEY, DEFAULT_MAX_IDLE_TOTAL);
    }

    SftpSessionPool(Duration idleTtl, int maxIdlePerKey, int maxIdleTotal) {
        if (idleTtl == null || idleTtl.isNegative()) {
            throw new IllegalArgumentException("an idle lifetime cannot be negative");
        }
        if (maxIdlePerKey < 0 || maxIdleTotal < 0) {
            throw new IllegalArgumentException("the idle bounds cannot be negative");
        }
        this.idleTtl = idleTtl;
        this.maxIdlePerKey = maxIdlePerKey;
        this.maxIdleTotal = maxIdleTotal;
    }

    /** One operation over one SFTP channel; it may throw the channel's own {@link IOException}. */
    @FunctionalInterface
    interface SftpOperation<T> {
        T run(SftpClient sftp) throws IOException;
    }

    /**
     * Runs one operation over a leased SFTP channel, translating its transport failure exactly as the adapter
     * always did and poisoning the lease first, so a broken connection cannot be handed to the next request.
     *
     * <p>A runtime failure whose cause chain holds an {@link IOException} poisons the lease too: an extraction that
     * wrapped a dropped upload in {@code AssetFilePartialOperationException} is still a dead connection. A plain
     * {@link IllegalArgumentException} is the caller's request being refused and leaves the connection healthy.
     */
    <T> T run(Asset asset, AssetCredentials credentials, String path, SftpOperation<T> operation) {
        Lease lease = lease(asset, credentials);
        try {
            try (SftpClient sftp = SftpClientFactory.instance()
                    .createSftpClient(lease.connection().session())) {
                return operation.run(sftp);
            }
        } catch (IOException failure) {
            lease.invalidate();
            return Failures.rethrow(SftpFailures.classify(path, failure));
        } catch (RuntimeException failure) {
            if (causedByTransport(failure)) {
                lease.invalidate();
            }
            return Failures.rethrow(failure);
        } finally {
            lease.close();
        }
    }

    /** Leases one authenticated connection, reusing an idle one for the same asset and secret when one is live. */
    Lease lease(Asset asset, AssetCredentials credentials) {
        SessionKey key = SessionKey.of(asset, credentials);
        MinaSshConnection pooled = take(key, System.nanoTime());
        if (pooled != null) {
            return new Lease(this, key, pooled);
        }
        return new Lease(this, key, MinaSshConnection.open(asset, credentials));
    }

    /**
     * Returns one connection to the pool or closes it. Called by {@link Lease#close()}; never throws, because the
     * request's own answer must win over a cleanup failure.
     */
    void release(SessionKey key, MinaSshConnection connection, boolean invalidated) {
        if (invalidated || !connection.isUsable()) {
            closeQuietly(connection);
            return;
        }
        boolean pooled = false;
        synchronized (this) {
            evictExpired(System.nanoTime());
            if (!closed) {
                Deque<IdleConnection> perKey = idle.computeIfAbsent(key, _ -> new ArrayDeque<>());
                if (perKey.size() < maxIdlePerKey && idleTotal() < maxIdleTotal) {
                    perKey.addLast(new IdleConnection(connection, System.nanoTime()));
                    pooled = true;
                }
            }
        }
        if (!pooled) {
            closeQuietly(connection);
        }
    }

    private synchronized MinaSshConnection take(SessionKey key, long now) {
        Deque<IdleConnection> perKey = idle.get(key);
        if (perKey == null) {
            return null;
        }
        while (!perKey.isEmpty()) {
            IdleConnection candidate = perKey.pollLast();
            if (candidate.expired(now, idleTtl) || !candidate.connection().isUsable()) {
                closeQuietly(candidate.connection());
                continue;
            }
            if (perKey.isEmpty()) {
                idle.remove(key);
            }
            return candidate.connection();
        }
        idle.remove(key);
        return null;
    }

    private void evictExpired(long now) {
        for (Map.Entry<SessionKey, Deque<IdleConnection>> entry : new ArrayList<>(idle.entrySet())) {
            Deque<IdleConnection> perKey = entry.getValue();
            perKey.removeIf(candidate -> {
                if (candidate.expired(now, idleTtl) || !candidate.connection().isUsable()) {
                    closeQuietly(candidate.connection());
                    return true;
                }
                return false;
            });
            if (perKey.isEmpty()) {
                idle.remove(entry.getKey());
            }
        }
    }

    private int idleTotal() {
        return idle.values().stream().mapToInt(Deque::size).sum();
    }

    /** Idle connections currently pooled; the deployment's tests read the bound through this. */
    synchronized int idleCount() {
        return idleTotal();
    }

    /**
     * Closes every idle connection one asset opened, whatever secret or pin it was pooled under.
     *
     * <p>A host-key reset calls this: the pool key already carries the pin, but clearing the pin and pinning
     * the same key again would otherwise let a session opened before the reset be reused after it, without the
     * verifier running in between. Connections leased at the moment of the reset are untouched - their own
     * close decides - so an in-flight request keeps the semantics it started with.
     *
     * @return how many idle connections were closed
     */
    synchronized int evictAsset(UUID assetId) {
        int evicted = 0;
        for (Map.Entry<SessionKey, Deque<IdleConnection>> entry : new ArrayList<>(idle.entrySet())) {
            if (!entry.getKey().assetId().equals(assetId)) {
                continue;
            }
            for (IdleConnection connection : entry.getValue()) {
                closeQuietly(connection.connection());
                evicted++;
            }
            idle.remove(entry.getKey());
        }
        return evicted;
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (Deque<IdleConnection> perKey : idle.values()) {
            for (IdleConnection connection : perKey) {
                closeQuietly(connection.connection());
            }
        }
        idle.clear();
    }

    private static boolean causedByTransport(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(MinaSshConnection connection) {
        try {
            connection.close();
        } catch (RuntimeException bestEffortFailure) {
            // swallow: the transport is already suspect; a cleanup failure must not become the request's answer.

            System.getLogger(SftpSessionPool.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** What identifies a reusable session: the asset, its pin and a digest of the secret that opened it. */
    record SessionKey(
            UUID assetId, String host, int port, String username, String hostKeyFingerprint, String credentialDigest) {

        static SessionKey of(Asset asset, AssetCredentials credentials) {
            return new SessionKey(
                    asset.id(),
                    asset.host(),
                    asset.port(),
                    asset.username(),
                    asset.hostKeyFingerprint(),
                    credentialDigest(credentials));
        }

        private static String credentialDigest(AssetCredentials credentials) {
            StringBuilder secret = new StringBuilder(credentials.authType().name()).append('\0');
            if (credentials.password() != null) {
                secret.append(credentials.password());
            } else {
                secret.append(credentials.privateKey())
                        .append('\0')
                        .append(credentials.passphrase() == null ? "" : credentials.passphrase());
            }
            return Digests.sha256Hex(secret.toString());
        }
    }

    private record IdleConnection(MinaSshConnection connection, long idleSinceNanos) {

        boolean expired(long now, Duration ttl) {
            return Duration.ofNanos(now - idleSinceNanos).compareTo(ttl) >= 0;
        }
    }

    /**
     * One request's exclusive hold on a connection. Closing it is the only way a connection returns to the pool;
     * invalidating it first is how a failed request says "this one is dead, close it".
     */
    static final class Lease implements AutoCloseable {

        private final SftpSessionPool pool;
        private final SessionKey key;
        private final MinaSshConnection connection;
        private boolean invalidated;
        private boolean closed;

        private Lease(SftpSessionPool pool, SessionKey key, MinaSshConnection connection) {
            this.pool = pool;
            this.key = key;
            this.connection = connection;
        }

        MinaSshConnection connection() {
            return connection;
        }

        /** Marks the connection as unusable, so closing the lease closes it instead of pooling it. */
        void invalidate() {
            invalidated = true;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            pool.release(key, connection, invalidated);
        }
    }
}
