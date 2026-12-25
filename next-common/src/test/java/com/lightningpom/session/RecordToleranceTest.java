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
package com.lightningpom.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What a peer that speaks an older (or newer) version of this contract does to the receiver, asserted
 * rather than remembered.
 *
 * <p>The asymmetry is the whole point: an unknown field is ignored, a missing one would fail to construct —
 * so the records default their collections to empty and put required fields behind a rejection that names
 * them. Agents drift in version far more often than servers do, which is why the tolerant direction has to
 * be the one a test protects.
 */
class RecordToleranceTest {

    private final FrameCodec codec = new FrameCodec();

    @Test
    void anAbsentCapabilityListIsNoCapabilitiesRatherThanAFailedFrame() {
        Hello hello = body("""
                {"major":1,"minor":0,"type":1,"seq":1,"issuedAt":%d,
                 "body":{"protocolVersion":{"major":1,"minor":0},"agentName":"a","publicKey":{"hex":"aa"},
                 "agentVersion":"1.0.0"}}""".formatted(Instant.now().getEpochSecond()), Hello.class);

        assertEquals(List.of(), hello.capabilities(), "a peer written before capabilities existed sends none");
    }

    @Test
    void anUnknownFieldIsIgnoredRatherThanRejected() {
        Hello hello = body("""
                {"major":1,"minor":0,"type":1,"seq":1,"issuedAt":%d,
                 "body":{"protocolVersion":{"major":1,"minor":0},"agentName":"a","publicKey":{"hex":"aa"},
                 "agentVersion":"1.0.0","capabilities":["exec"],"chunkBytes":131072,
                 "futureThing":{"also":"unknown"}}}""".formatted(Instant.now().getEpochSecond()), Hello.class);

        assertEquals(List.of("exec"), hello.capabilities());
    }

    @Test
    void anAbsentEnvironmentIsAnEmptyEnvironment() {
        CommandExecutionSpec spec = body("""
                {"major":1,"minor":0,"type":93,"seq":1,"issuedAt":%d,
                 "body":{"commandId":"c-1","argv":["/bin/true"],"rootId":"build",
                 "relativePath":".","timeoutMillis":5000}}
                """.formatted(Instant.now().getEpochSecond()), CommandExecutionSpec.class);

        assertEquals(Map.of(), spec.environment());
        assertEquals(List.of("/bin/true"), spec.argv());
    }

    @Test
    void anAbsentRunningCommandListIsNothingRunningRatherThanAFailedFrame() {
        Heartbeat beat = body("""
                {"major":1,"minor":0,"type":5,"seq":1,"issuedAt":%d,
                 "body":{"uptimeMillis":1000,"agentProtocolVersion":{"major":1,"minor":0}}}
                """.formatted(Instant.now().getEpochSecond()), Heartbeat.class);

        assertEquals(List.of(), beat.runningCommands(), "an agent that predates the field reports nothing");
        assertEquals(1000L, beat.uptimeMillis());
    }

    @Test
    void anAbsentCompletedTransferListIsNothingCompletedRatherThanAFailedFrame() {
        Heartbeat beat = body("""
                {"major":1,"minor":0,"type":5,"seq":1,"issuedAt":%d,
                 "body":{"uptimeMillis":1000,"agentProtocolVersion":{"major":1,"minor":0},
                         "runningCommands":["c-1"]}}
                """.formatted(Instant.now().getEpochSecond()), Heartbeat.class);

        assertEquals(List.of("c-1"), beat.runningCommands());
        assertEquals(
                List.of(),
                beat.completedTransfers(),
                "an agent that predates the field has published nothing to reconcile");
    }

    @Test
    void aMissingRequiredArgumentVectorIsRejectedByNameNotWithANullPointer() {
        String frame = """
                {"major":1,"minor":0,"type":93,"seq":1,"issuedAt":%d,
                 "body":{"commandId":"c-1","timeoutMillis":5000}}""".formatted(Instant.now().getEpochSecond());

        InvalidFrameException failure =
                assertThrows(InvalidFrameException.class, () -> body(frame, CommandExecutionSpec.class));
        assertTrue(rootMessage(failure).contains("argv must contain at least the executable"), rootMessage(failure));
    }

    @Test
    void aBodyOfTheWrongShapeIsAFrameProblemNotASessionProblem() {
        String frame = """
                {"major":1,"minor":0,"type":5,"seq":1,"issuedAt":%d,
                 "body":{"uptimeMillis":1000,"agentProtocolVersion":{"major":1,"minor":0},
                         "runningCommands":"not-a-list"}}""".formatted(Instant.now().getEpochSecond());

        assertThrows(InvalidFrameException.class, () -> body(frame, Heartbeat.class));
    }

    private <T> T body(String json, Class<T> type) {
        return codec.body(codec.decode(json), type);
    }

    private static String rootMessage(Throwable failure) {
        StringBuilder chain = new StringBuilder();
        for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
            chain.append(cursor.getMessage()).append(' ');
        }
        return chain.toString();
    }

    /**
     * Guards the guard: the codes below are what these tests are written against, and a renumbered enum
     * would otherwise make every assertion above vacuous.
     */
    @Test
    void theCodesUnderTestAreTheCodesOnTheWire() {
        assertEquals(1, MsgType.HELLO.code());
        assertEquals(5, MsgType.HEARTBEAT.code());
        assertEquals(93, MsgType.COMMAND_DISPATCH_V2.code());
    }
}
