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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.SealedSecret;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P-4 against a real SFTP server: the pool reuses one authenticated connection for the same asset and secret,
 * and every rule the one-connection-per-call design rested on stays true - a failed transport is dropped, an idle
 * connection expires, a different secret never borrows somebody else's session, and a pinned host key is checked
 * before any connection enters the pool.
 */
class SftpSessionPoolTest {

    private static final String SECRET = "sftp-pool-secret";

    @TempDir
    Path root;

    private SshServer server;
    private SftpSessionPool pool;
    private AssetCredentials credentials;
    /** One id per test: the pool key includes the asset, so two random ids would never be the same key. */
    private UUID assetId;

    @BeforeEach
    void startAnSftpServer() throws IOException {
        Files.writeString(root.resolve("hello.txt"), "hello over sftp\n", StandardCharsets.UTF_8);
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(
                new SimpleGeneratorHostKeyProvider(Path.of("target/sftp-pool-host-" + UUID.randomUUID() + ".ser")));
        server.setPasswordAuthenticator((username, password, session) -> SECRET.equals(password));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        server.setFileSystemFactory(new VirtualFileSystemFactory(root));
        server.start();
        credentials = AssetCredentials.password(SECRET);
        assetId = UUID.randomUUID();
        pool = new SftpSessionPool();
    }

    @AfterEach
    void stopTheServerAndThePool() throws IOException {
        if (pool != null) {
            pool.close();
        }
        if (server != null) {
            server.stop(true);
        }
    }

    @Test
    void theSameAssetAndSecretReuseTheAuthenticatedConnectionWithinTheIdleWindow() {
        MinaSshConnection first;
        SftpSessionPool.Lease lease = pool.lease(asset(null), credentials);
        try {
            first = lease.connection();
        } finally {
            lease.close();
        }
        assertEquals(1, pool.idleCount(), "a finished call leaves its session for the next one");

        SftpSessionPool.Lease reused = pool.lease(asset(null), credentials);
        try {
            assertSame(first, reused.connection(), "the second request must not pay for another handshake");
            assertTrue(reused.connection().isUsable());
        } finally {
            reused.close();
        }
    }

    @Test
    void aFailedLeaseIsClosedInsteadOfReturnedToThePool() {
        SftpSessionPool.Lease failed = pool.lease(asset(null), credentials);
        MinaSshConnection dead = failed.connection();
        failed.invalidate();
        failed.close();

        assertEquals(0, pool.idleCount(), "a poisoned lease is a dead connection, not a cache entry");
        assertFalse(dead.isUsable(), "the invalidated connection was closed");

        SftpSessionPool.Lease fresh = pool.lease(asset(null), credentials);
        try {
            assertNotSame(dead, fresh.connection(), "the next request gets a new authenticated connection");
        } finally {
            fresh.close();
        }
    }

    @Test
    void aTransportThePeerAlreadyClosedIsNotHandedOutAgain() {
        SftpSessionPool.Lease closed = pool.lease(asset(null), credentials);
        closed.connection().close();
        closed.close();

        assertEquals(0, pool.idleCount(), "a closed session is evicted on release");
    }

    @Test
    void anIdleConnectionPastItsWindowIsClosedAndReopened() throws Exception {
        pool.close();
        pool = new SftpSessionPool(Duration.ofMillis(5), 1, 8);

        SftpSessionPool.Lease first = pool.lease(asset(null), credentials);
        MinaSshConnection idle = first.connection();
        first.close();

        Thread.sleep(20);
        SftpSessionPool.Lease second = pool.lease(asset(null), credentials);
        try {
            assertNotSame(
                    idle,
                    second.connection(),
                    "the idle window is what keeps a stored credential from"
                            + " living past the request that needed it");
            assertFalse(idle.isUsable(), "the expired connection was closed");
        } finally {
            second.close();
        }
    }

    @Test
    void aDifferentSecretNeverBorrowsAnIdleSession() {
        SftpSessionPool.Lease known = pool.lease(asset(null), credentials);
        MinaSshConnection pooled = known.connection();
        known.close();

        assertThrows(
                SshAuthFailedException.class,
                () -> pool.lease(asset(null), AssetCredentials.password("wrong-secret")),
                "the pool opens its own connection for another secret instead of reusing this one");

        assertEquals(1, pool.idleCount(), "the refused attempt left the known-good session untouched");
        SftpSessionPool.Lease reused = pool.lease(asset(null), credentials);
        try {
            assertSame(pooled, reused.connection());
        } finally {
            reused.close();
        }
    }

    @Test
    void aPinnedHostKeyIsCheckedBeforeAnyConnectionJoinsThePool() throws IOException {
        String fingerprint;
        try (MinaSshConnection probe = MinaSshConnection.open(asset(null), credentials)) {
            fingerprint = probe.hostKeyFingerprint();
        }

        Asset pinned = asset(fingerprint);
        SftpSessionPool.Lease accepted = pool.lease(pinned, credentials);
        MinaSshConnection pooled = accepted.connection();
        accepted.close();
        assertEquals(fingerprint, pooled.hostKeyFingerprint());

        Asset otherPin = asset("SHA-256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        assertThrows(
                HostKeyChangedException.class,
                () -> pool.lease(otherPin, credentials),
                "a pin that does not match is refused inside the key verifier, before a credential is offered");
        assertEquals(1, pool.idleCount(), "the refused connection never entered the pool");

        SftpSessionPool.Lease reused = pool.lease(pinned, credentials);
        try {
            assertSame(pooled, reused.connection(), "a session accepted under one pin is only ever reused for it");
        } finally {
            reused.close();
        }
    }

    @Test
    void aTransportFailureIsTranslatedAndTheLeaseIsDropped() {
        assertThrows(
                AssetFileNotFoundException.class,
                () -> pool.run(asset(null), credentials, "/no-such-file", sftp -> sftp.lstat("/no-such-file")));
        assertEquals(0, pool.idleCount(), "a failed operation's connection is suspect, so it is not pooled");
    }

    @Test
    void aSuccessfulOperationReturnsItsConnectionToThePool() {
        String listed = pool.run(asset(null), credentials, "/hello.txt", sftp -> {
            sftp.lstat("/hello.txt");
            return "listed";
        });

        assertEquals("listed", listed);
        assertEquals(1, pool.idleCount(), "the operation's connection is reusable after it answers");
    }

    /**
     * A host-key reset evicts the asset's idle sessions: the next request must open (and re-run the key
     * verifier for) a new connection instead of inheriting one accepted before the reset.
     */
    @Test
    void aHostKeyResetEvictsTheAssetsIdleSessions() {
        SftpSessionPool.Lease first = pool.lease(asset(null), credentials);
        MinaSshConnection before = first.connection();
        first.close();
        assertEquals(1, pool.idleCount());

        assertEquals(1, pool.evictAsset(assetId), "the reset closes what this asset pooled");
        assertEquals(0, pool.idleCount());
        assertFalse(before.isUsable(), "an evicted connection is closed, not cached");

        SftpSessionPool.Lease after = pool.lease(asset(null), credentials);
        try {
            assertNotSame(before, after.connection(), "the request after a reset pays for a new handshake");
        } finally {
            after.close();
        }
    }

    @Test
    void releasingAfterThePoolClosedClosesTheConnectionInsteadOfPoolingIt() {
        SftpSessionPool closing = new SftpSessionPool();
        SftpSessionPool.Lease lease = closing.lease(asset(null), credentials);
        MinaSshConnection connection = lease.connection();

        closing.close();
        lease.close();

        assertFalse(connection.isUsable(), "a lease that ends after shutdown must not resurrect a pooled session");
        assertEquals(0, closing.idleCount());
    }

    @Test
    void theIdleBoundsCannotBeNegative() {
        assertThrows(IllegalArgumentException.class, () -> new SftpSessionPool(Duration.ofSeconds(1), -1, 8));
        assertThrows(IllegalArgumentException.class, () -> new SftpSessionPool(Duration.ofSeconds(1), 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new SftpSessionPool(Duration.ofSeconds(-1), 1, 8));
    }

    @Test
    void closingThePoolClosesEveryIdleConnection() {
        SftpSessionPool.Lease lease = pool.lease(asset(null), credentials);
        MinaSshConnection pooled = lease.connection();
        lease.close();

        pool.close();

        assertEquals(0, pool.idleCount());
        assertFalse(pooled.isUsable(), "the bean's destroy path closes the credential-bearing transports");
    }

    private Asset asset(String hostKeyFingerprint) {
        Instant now = Instant.now();
        return new Asset(
                assetId,
                TenantId.STANDALONE,
                "sftp-pool-box",
                "127.0.0.1",
                server.getPort(),
                "sftp-user",
                AssetAuthType.PASSWORD,
                new SealedSecret("v1:unused-by-this-test", 1),
                hostKeyFingerprint,
                null,
                now,
                "tester",
                now,
                "tester");
    }
}
