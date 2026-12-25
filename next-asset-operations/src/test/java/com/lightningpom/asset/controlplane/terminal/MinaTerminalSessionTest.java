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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.SealedSecret;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.shell.InteractiveProcessShellFactory;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MinaTerminalSessionTest {

    private Path directory;
    private SshServer server;

    @BeforeEach
    void startAnSshServer() throws IOException {
        directory = Files.createTempDirectory("lightningpom-terminal");
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(directory.resolve("hostkey.ser")));
        server.setPasswordAuthenticator((username, password, session) -> "secret".equals(password));
        server.setShellFactory(InteractiveProcessShellFactory.INSTANCE);
        server.start();
    }

    @AfterEach
    void stopTheServer() throws IOException {
        if (server != null) {
            server.stop(true);
        }
    }

    @Test
    void aShellEchoesWhatIsWritten() throws Exception {
        try (TerminalSession session = TerminalSession.open(asset(null), AssetCredentials.password("secret"), 80, 24)) {
            OutputStream input = session.input();
            input.write("echo hello-from-terminal\n".getBytes(StandardCharsets.UTF_8));
            input.flush();

            String output = readUntil(session.output(), "hello-from-terminal", Duration.ofSeconds(15));
            assertTrue(output.contains("hello-from-terminal"), output);
            session.resize(120, 40);
        }
    }

    @Test
    void aChangedHostKeyIsRefusedBeforeTheShellOpens() {
        assertThrows(
                HostKeyChangedException.class,
                () -> TerminalSession.open(
                        asset("SHA-256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"),
                        AssetCredentials.password("secret"),
                        80,
                        24));
    }

    @Test
    void aWrongPasswordIsAnAuthenticationFailure() {
        assertThrows(
                SshAuthFailedException.class,
                () -> TerminalSession.open(asset(null), AssetCredentials.password("wrong"), 80, 24));
    }

    /**
     * Drains the shell's output until the needle shows up. The read is the condition, not a sleep before a
     * sample: each poll takes whatever the channel has made available since the previous one, which is also
     * what lets the failure message carry everything the shell did say.
     */
    private static String readUntil(InputStream stream, String needle, Duration timeout) throws Exception {
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        try {
            await().atMost(timeout)
                    .pollInterval(Duration.ofMillis(20))
                    .alias("shell output containing \"" + needle + "\"")
                    .until(() -> {
                        while (stream.available() > 0) {
                            int read = stream.read(buffer);
                            if (read < 0) {
                                break;
                            }
                            collected.write(buffer, 0, read);
                        }
                        return collected.toString(StandardCharsets.UTF_8).contains(needle);
                    });
        } catch (ConditionTimeoutException _) {
            fail("did not see " + needle + " within " + timeout + "; output so far: "
                    + collected.toString(StandardCharsets.UTF_8));
        }
        return collected.toString(StandardCharsets.UTF_8);
    }

    private Asset asset(String fingerprint) {
        Instant at = Instant.parse("2026-11-09T12:00:00Z");
        return new Asset(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                "terminal",
                "127.0.0.1",
                server.getPort(),
                "probe-user",
                AssetAuthType.PASSWORD,
                new SealedSecret("not-used-by-the-session", 1),
                fingerprint,
                null,
                at,
                "tester",
                at,
                "tester");
    }
}
