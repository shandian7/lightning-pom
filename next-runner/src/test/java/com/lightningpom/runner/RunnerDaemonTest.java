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
package com.lightningpom.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.Hello;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The runner's process entry against a control plane that says the session protocol.
 *
 * <p>{@code RunnerDaemon} is the shipped loop - resolve identity, hold one outbound session, answer its
 * heartbeat, hand each BUILD_OPEN to the build daemon, come back with backoff - and it had no test at all:
 * every other suite drives the pieces underneath it. The fake peer here owns exactly the one surface the
 * daemon cannot be exercised without (the WebSocket session), and deliberately leaves the signed challenge
 * and the HTTP enrollment door to the suites that own them; see {@link FakeControlPlane}.
 */
class RunnerDaemonTest {

    @TempDir
    Path work;

    private FakeControlPlane plane;
    private Thread daemonThread;

    @AfterEach
    void stop() throws InterruptedException {
        if (daemonThread != null) {
            daemonThread.interrupt();
            daemonThread.join(Duration.ofSeconds(20).toMillis());
        }
        if (plane != null) {
            plane.close();
        }
    }

    /**
     * The daemon's own promise: keep a session and come back when it ends. The greeting carries the name it
     * was started with, the heartbeat proves the liveness loop runs, and dropping the socket proves the
     * episode boundary - the second HELLO is the reconnect, not the first.
     */
    @Test
    void itKeepsASessionAnsweringHeartbeatsAndComesBackWhenTheSessionEnds() throws Exception {
        startDaemon();

        Hello first = plane.awaitHello(Duration.ofSeconds(20));
        assertEquals("build-test", first.agentName(), "the greeting names the runner this daemon was started as");
        plane.awaitHeartbeats(2, Duration.ofSeconds(10));
        int before = plane.sessionsAccepted();

        plane.dropSession();

        plane.awaitHello(Duration.ofSeconds(20));
        assertTrue(
                plane.sessionsAccepted() >= before + 1,
                "the daemon did not open a second session after the first ended");
    }

    /**
     * A BUILD_OPEN is answered by exactly one BUILD_END, whatever ended it. An unreachable repository is a
     * real refusal rather than a silent drop, which is what makes the frame path worth measuring: the
     * control plane never has to distinguish "the runner died" from "the build failed".
     */
    @Test
    void aBuildOpenIsDelegatedToTheBuildDaemonAndAnsweredWithOneEnd() throws Exception {
        startDaemon();
        plane.awaitHello(Duration.ofSeconds(20));

        BuildOpen open = new BuildOpen(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                1,
                "https://127.0.0.1:1/unreachable.git",
                "HEAD",
                null,
                "true",
                60_000,
                null,
                List.of(),
                7);
        plane.openBuild(open);

        BuildEnd end = plane.awaitBuildEnd(Duration.ofSeconds(20));
        assertEquals(open.requestId(), end.requestId(), "the end answers the open it belongs to");
        assertNotNull(end.failed(), "an unreachable repository is a named failure, not a silent end");
    }

    /** Starts the shipped daemon against the fake, on an identity the keystore already reports enrolled. */
    private void startDaemon() throws Exception {
        Path data = work.resolve("runner-data");
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(data).loadOrGenerate();
        new AgentKeyStore(data).markEnrolled(identity);

        plane = FakeControlPlane.start(200);
        RunnerSettings settings =
                new RunnerSettings(plane.sessionEndpoint(), "build-test", data, Duration.ofSeconds(5), false, null);
        daemonThread =
                Thread.ofPlatform().name("runner-under-test").daemon().start(() -> new RunnerDaemon(settings).run());
    }
}
