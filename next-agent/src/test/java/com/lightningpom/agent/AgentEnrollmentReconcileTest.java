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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionRejectedException;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.ProtocolVersion;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentEnrollmentReconcileTest {

    @Test
    void aSignedAcknowledgementRestoresTheLocalMarker(@TempDir Path dir) throws Exception {
        AgentKeyStore keys = new AgentKeyStore(dir);
        AgentKeyStore.AgentIdentity identity = keys.loadOrGenerate();

        assertEquals(
                AgentEnrollment.Outcome.READY,
                AgentEnrollment.reconcile(
                        timeout -> new HelloAck(ProtocolVersion.CURRENT, "session-1", "agent-1", 15_000),
                        dir,
                        identity,
                        "web-1"));
        assertTrue(keys.isEnrolled(identity));
    }

    @Test
    void anExplicitRefusalIsFinalButATransportFailureIsRetryable(@TempDir Path dir) throws Exception {
        AgentKeyStore keys = new AgentKeyStore(dir);
        AgentKeyStore.AgentIdentity identity = keys.loadOrGenerate();

        assertEquals(
                AgentEnrollment.Outcome.FATAL,
                AgentEnrollment.reconcile(
                        timeout -> {
                            throw new AgentSessionRejectedException("revoked");
                        },
                        dir,
                        identity,
                        "web-1"));
        assertEquals(
                AgentEnrollment.Outcome.RETRY,
                AgentEnrollment.reconcile(
                        timeout -> {
                            throw new IllegalStateException("offline");
                        },
                        dir,
                        identity,
                        "web-1"));
    }
}
