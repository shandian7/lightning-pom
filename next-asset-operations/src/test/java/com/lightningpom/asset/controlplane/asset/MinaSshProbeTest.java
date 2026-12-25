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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.SealedSecret;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.pubkey.AcceptAllPublickeyAuthenticator;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MinaSshProbeTest {

    private static final String USER = "probe-user";
    private static final String PASSWORD = "probe-secret";

    private final MinaSshProbe probe = new MinaSshProbe();
    private Path directory;
    private SshServer server;

    @BeforeEach
    void startAnSshServer() throws IOException {
        directory = Files.createTempDirectory("lightningpom-ssh-probe");
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(directory.resolve("hostkey.ser")));
        server.setPasswordAuthenticator((username, password, session) -> PASSWORD.equals(password));
        server.setPublickeyAuthenticator(AcceptAllPublickeyAuthenticator.INSTANCE);
        server.start();
    }

    @AfterEach
    void stopTheServer() throws IOException {
        if (server != null) {
            server.stop(true);
        }
    }

    @Test
    void aPasswordProbeReturnsTheHostKey() {
        ProbeResult result = probe.probe(asset(null), AssetCredentials.password(PASSWORD));

        assertTrue(result.hostKeyFingerprint().startsWith("SHA-256:"), result.hostKeyFingerprint());
    }

    @Test
    void aPinnedFingerprintThatMatchesIsAccepted() {
        ProbeResult first = probe.probe(asset(null), AssetCredentials.password(PASSWORD));

        ProbeResult second = probe.probe(asset(first.hostKeyFingerprint()), AssetCredentials.password(PASSWORD));

        assertEquals(first.hostKeyFingerprint(), second.hostKeyFingerprint());
    }

    @Test
    void aChangedHostKeyIsRefused() {
        HostKeyChangedException failure = assertThrows(
                HostKeyChangedException.class,
                () -> probe.probe(
                        asset("SHA-256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"),
                        AssetCredentials.password(PASSWORD)));

        assertNotEquals(failure.pinned(), failure.presented());
        assertTrue(failure.presented().startsWith("SHA-256:"), failure.presented());
    }

    @Test
    void aWrongPasswordIsAnAuthenticationFailure() {
        SshAuthFailedException failure = assertThrows(
                SshAuthFailedException.class,
                () -> probe.probe(asset(null), AssetCredentials.password("not-the-password")));

        assertTrue(failure.getMessage().contains("refused"), failure.getMessage());
    }

    @Test
    void aPrivateKeyProbeAuthenticates() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'})
                        .encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";

        ProbeResult result = probe.probe(asset(null), AssetCredentials.privateKey(pem, null));

        assertFalse(result.hostKeyFingerprint().isBlank());
    }

    @Test
    void aClosedPortIsUnreachable() throws IOException {
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }

        assertThrows(
                AssetUnreachableException.class,
                () -> probe.probe(assetAt(closed, null), AssetCredentials.password(PASSWORD)));
    }

    private Asset asset(String fingerprint) {
        return assetAt(server.getPort(), fingerprint);
    }

    private static Asset assetAt(int port, String fingerprint) {
        return new Asset(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                "probe",
                "127.0.0.1",
                port,
                USER,
                AssetAuthType.PASSWORD,
                new SealedSecret("not-used-by-the-probe", 1),
                fingerprint,
                null,
                Instant.now(),
                "test",
                Instant.now(),
                "test");
    }
}
