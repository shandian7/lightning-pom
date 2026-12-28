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

import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.InvalidKeyMaterialException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.security.Digests;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.core.CoreModuleProperties;

/**
 * One authenticated SSH connection, shared by the probe, the terminal and the file manager's short-lived pool.
 *
 * <p>The host key is checked inside the key verifier, which runs before authentication, so no credential is
 * ever offered to a host whose pinned identity differs. A first contact (no pin) accepts and returns the
 * fingerprint; the caller decides whether that is a pin or a refusal.
 *
 * <p>The fingerprint is SHA-256 over the encoded public key, prefixed {@code SHA-256:}; both ends of the
 * comparison are written here, and the UI shows exactly the stored string.
 */
public final class MinaSshConnection implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration AUTH_TIMEOUT = Duration.ofSeconds(10);

    /**
     * A host that stops answering must not pin a request thread forever. Every synchronous file call and every
     * terminal writes through this connection, so the ceiling is one number: ten minutes without a single byte in
     * either direction is a dead peer, not a slow archive. The terminal has its own, shorter idle rule; this one
     * is the transport's backstop for the paths that have no watchdog.
     */
    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(10);

    /** A keepalive request every minute is what keeps NAT and a quiet PTY from being mistaken for an idle peer. */
    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(60);

    private static final String KEY_NAME = "asset-private-key";

    private final SshClient client;
    private final ClientSession session;
    private final String hostKeyFingerprint;

    private MinaSshConnection(SshClient client, ClientSession session, String hostKeyFingerprint) {
        this.client = client;
        this.session = session;
        this.hostKeyFingerprint = hostKeyFingerprint;
    }

    public static MinaSshConnection open(Asset asset, AssetCredentials credentials) {
        AtomicReference<String> presented = new AtomicReference<>();
        SshClient client = SshClient.setUpDefaultClient();
        // Both are properties on the factory, not on the session: a session created by this client inherits the
        // idle ceiling and the keepalive, so there is no second place a caller has to remember to set them.
        CoreModuleProperties.IDLE_TIMEOUT.set(client, IDLE_TIMEOUT);
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(client, HEARTBEAT_INTERVAL);
        client.setServerKeyVerifier((session, remoteAddress, serverKey) -> {
            String shown = fingerprint(serverKey);
            presented.set(shown);
            String pinned = asset.hostKeyFingerprint();
            return pinned == null || pinned.equals(shown);
        });
        client.start();
        ClientSession session = null;
        boolean opened = false;
        try {
            session = client.connect(asset.username(), asset.host(), asset.port())
                    .verify(CONNECT_TIMEOUT)
                    .getSession();
            if (credentials.password() != null) {
                session.addPasswordIdentity(credentials.password());
            } else {
                for (KeyPair pair : loadKeyPairs(session, credentials)) {
                    session.addPublicKeyIdentity(pair);
                }
            }
            session.auth().verify(AUTH_TIMEOUT);
            opened = true;
            return new MinaSshConnection(client, session, presented.get());
        } catch (SshException e) {
            return Failures.rethrow(classify(asset, presented.get(), e));
        } catch (IOException e) {
            return Failures.rethrow(unreachableOrChanged(asset, presented.get(), e));
        } catch (GeneralSecurityException e) {
            throw new InvalidKeyMaterialException("cannot read the stored private key", e);
        } finally {
            if (!opened) {
                if (session != null) {
                    session.close(true);
                }
                client.stop();
            }
        }
    }

    public ClientSession session() {
        return session;
    }

    public String hostKeyFingerprint() {
        return hostKeyFingerprint;
    }

    /**
     * Whether this connection can still be handed to another operation. The pool asks before it reuses one and
     * before it keeps one: a session the peer or the transport has already closed is not a cache hit but a
     * failure waiting to be classified as an unreachable host.
     */
    public boolean isUsable() {
        return session.isOpen();
    }

    @Override
    public void close() {
        session.close(true);
        client.stop();
    }

    private static Collection<KeyPair> loadKeyPairs(ClientSession session, AssetCredentials credentials)
            throws IOException, GeneralSecurityException {
        FilePasswordProvider password =
                credentials.passphrase() == null || credentials.passphrase().isEmpty()
                        ? FilePasswordProvider.EMPTY
                        : FilePasswordProvider.of(credentials.passphrase());
        try (InputStream key = new ByteArrayInputStream(credentials.privateKey().getBytes(StandardCharsets.UTF_8))) {
            Collection<KeyPair> pairs = SecurityUtils.getKeyPairResourceParser()
                    .loadKeyPairs(session, NamedResource.ofName(KEY_NAME), password, key);
            if (pairs == null || pairs.isEmpty()) {
                throw new InvalidKeyMaterialException("the stored private key contains no key pair", null);
            }
            return pairs;
        }
    }

    private static RuntimeException classify(Asset asset, String shown, SshException failure) {
        String pinned = asset.hostKeyFingerprint();
        if (pinned != null && shown != null && !pinned.equals(shown)) {
            return new HostKeyChangedException(pinned, shown);
        }
        if (shown != null) {
            return new SshAuthFailedException("the host refused the stored credentials", failure);
        }
        return new AssetUnreachableException("cannot reach " + asset.host() + ":" + asset.port(), failure);
    }

    private static RuntimeException unreachableOrChanged(Asset asset, String shown, IOException failure) {
        String pinned = asset.hostKeyFingerprint();
        if (pinned != null && shown != null && !pinned.equals(shown)) {
            return new HostKeyChangedException(pinned, shown);
        }
        return new AssetUnreachableException("cannot reach " + asset.host() + ":" + asset.port(), failure);
    }

    private static String fingerprint(PublicKey key) {
        byte[] digest = Digests.sha256(key.getEncoded());
        return Asset.FINGERPRINT_PREFIX + Base64.getEncoder().withoutPadding().encodeToString(digest);
    }
}
