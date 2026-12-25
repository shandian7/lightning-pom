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
import com.lightningpom.agent.session.ReconnectPolicy;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.time.Duration;

/** The reconnection-loop helpers the agent and the build runner both drive around their session client. */
public final class DaemonSupport {

    private DaemonSupport() {}

    /** @return false when the wait was interrupted and the daemon should stop. */
    public static boolean pause(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Opens one session episode; an interrupt during connect is a clean shutdown, not a failure. */
    public static HelloAck open(
            AgentSessionClient client, Duration attemptTimeout, ReconnectPolicy policy, Logger log) {
        try {
            return client.connect(attemptTimeout, Integer.MAX_VALUE, policy);
        } catch (IllegalStateException e) {
            if (Thread.currentThread().isInterrupted()) {
                log.log(Level.INFO, "shutting down");
                return null;
            }
            throw e;
        }
    }

    /** Loads the persisted identity or generates the first one under the daemon's data directory. */
    public static AgentKeyStore.AgentIdentity loadIdentity(Path dataDirectory) {
        try {
            return new AgentKeyStore(dataDirectory).loadOrGenerate();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open the identity store at " + dataDirectory, e);
        }
    }
}
