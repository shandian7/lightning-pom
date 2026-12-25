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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceActionRequest;
import com.lightningpom.protocol.SwarmServiceActionResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class FrameCodecTest {

    private final FrameCodec codec = new FrameCodec();
    private final Instant at = Instant.parse("2026-11-01T10:15:30Z");

    /**
     * The cluster half of the Swarm action frame: the nested argument group and the nullable service half have
     * to survive the same JSON path the agent and the control plane actually use. A record test alone would
     * not see a nested record that Jackson cannot rebuild.
     */
    @Test
    void aClusterSwarmActionSurvivesTheFrameRoundTrip() {
        SwarmClusterActionArgs args = SwarmClusterActionArgs.updateNode("node-1", "DRAIN", "WORKER");
        SwarmServiceActionRequest sent =
                new SwarmServiceActionRequest("r1", SwarmServiceAction.UPDATE_NODE, null, null, null, null, args);

        DecodedFrame frame =
                codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.SWARM_SERVICE_ACTION_REQUEST, 9, at, sent));
        SwarmServiceActionRequest received = codec.body(frame, SwarmServiceActionRequest.class);

        assertEquals(SwarmServiceAction.UPDATE_NODE, received.action());
        assertEquals(null, received.serviceId());
        assertEquals("node-1", received.cluster().nodeId());
        assertEquals("DRAIN", received.cluster().availability());
        assertEquals("WORKER", received.cluster().role());

        SwarmServiceActionResult result =
                new SwarmServiceActionResult("r1", SwarmServiceAction.UPDATE_NODE, null, "node-1");
        DecodedFrame resultFrame = codec.decode(
                codec.encode(ProtocolVersion.CURRENT, MsgType.SWARM_SERVICE_ACTION_RESULT, 10, at, result));
        assertEquals(
                "node-1",
                codec.body(resultFrame, SwarmServiceActionResult.class).nodeId());
    }

    @Test
    void keyMaterialSurvivesARoundTrip() {
        OpaqueBytes publicKey = OpaqueBytes.fromHex("302a06072a8648ce3d020106082a8648ce3d030107032100");
        Hello sent = new Hello(ProtocolVersion.CURRENT, "web-01", publicKey, "1.0.0", List.of("exec", "files"));

        DecodedFrame frame = codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.HELLO, 7, at, sent));
        Hello received = codec.body(frame, Hello.class);

        assertEquals(ProtocolVersion.CURRENT, frame.version());
        assertEquals(MsgType.HELLO, frame.type());
        assertEquals(7L, frame.seq());
        assertEquals(at, frame.issuedAt());
        assertEquals(publicKey, received.publicKey());
        assertEquals(List.of("exec", "files"), received.capabilities());
    }

    @Test
    void shellMetacharactersArriveAsLiteralArguments() {
        CommandExecutionSpec sent = new CommandExecutionSpec(
                "cmd-1",
                List.of("bash", "-c", "echo hi", "a;b", "$(whoami)", "x\ny"),
                "build",
                "sub/dir",
                30_000,
                Map.of("LANG", "C.UTF-8"),
                List.of("/opt/tool/bin"),
                "exec-policy/1");

        CommandExecutionSpec received = codec.body(
                codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.COMMAND_DISPATCH_V2, 1, at, sent)),
                CommandExecutionSpec.class);

        assertEquals(sent.argv(), received.argv());
        assertEquals(sent.environment(), received.environment());
        assertEquals(sent.rootId(), received.rootId());
        assertEquals(sent.relativePath(), received.relativePath());
        assertEquals(sent.pathPrepend(), received.pathPrepend());
        assertEquals(30_000L, received.timeoutMillis());
    }

    @Test
    void digestsAndOptionalFieldsRoundTrip() {
        OpaqueBytes digest = OpaqueBytes.fromHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        CommandResult sent =
                new CommandResult("cmd-1", 0, digest, 12, CommandResult.EMPTY_SHA256, 0, false, false, false);

        CommandResult received = codec.body(
                codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.COMMAND_RESULT, 2, at, sent)),
                CommandResult.class);

        assertEquals(digest, received.stdoutSha256());
        assertEquals(0, received.exitCode());
    }

    @Test
    void aPhaseOneCommandResultWithoutOutputCollectionFieldsStillDecodes() {
        OpaqueBytes digest = CommandResult.EMPTY_SHA256;
        String frame = codec.encode(
                ProtocolVersion.CURRENT,
                MsgType.COMMAND_RESULT,
                2,
                at,
                Map.of(
                        "commandId",
                        "legacy-cmd",
                        "exitCode",
                        0,
                        "stdoutSha256",
                        digest,
                        "stdoutBytes",
                        0,
                        "stderrSha256",
                        digest,
                        "stderrBytes",
                        0,
                        "truncated",
                        false,
                        "timedOut",
                        false,
                        "outputIncomplete",
                        false));

        CommandResult received = codec.body(codec.decode(frame), CommandResult.class);

        assertEquals("legacy-cmd", received.commandId());
        assertEquals(List.of(), received.outputs());
        assertFalse(received.outputTruncated());
        assertFalse(received.outputStreamIncomplete());
    }

    @Test
    void challengeAndAckKeepTheirTypes() {
        Challenge challenge = new Challenge("s-1", OpaqueBytes.fromHex("aa".repeat(32)), at.getEpochSecond() + 30);
        DecodedFrame decoded = codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.CHALLENGE, 3, at, challenge));
        assertEquals(challenge, codec.body(decoded, Challenge.class));

        HelloAck ack = new HelloAck(new ProtocolVersion(1, 2), "s-1", "cred-9", 15_000);
        HelloAck readBack = codec.body(
                codec.decode(codec.encode(new ProtocolVersion(1, 2), MsgType.HELLO_ACK, 4, at, ack)), HelloAck.class);
        assertEquals(ack, readBack);

        ChallengeAnswer answer = new ChallengeAnswer("s-1", OpaqueBytes.fromHex("bb11"));
        assertEquals(
                answer,
                codec.body(
                        codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.CHALLENGE_ANSWER, 5, at, answer)),
                        ChallengeAnswer.class));
    }

    @Test
    void framesWithoutABodyAreRejectedWhenOneIsAskedFor() {
        DecodedFrame frame = codec.decode(codec.encode(ProtocolVersion.CURRENT, MsgType.HEARTBEAT, 6, at, null));
        assertFalse(frame.hasBody());
        assertThrows(InvalidFrameException.class, () -> codec.body(frame, Hello.class));
    }

    /**
     * The frames a broken peer, a proxy rewriting bytes, or a hostile client sends: prose, an array
     * where an object belongs, a header with fields missing, a discriminator nobody has, and one that
     * spells a member name where the wire wants a number. Each must be refused whole — never half-read.
     */
    static Stream<String> malformedFrames() {
        return Stream.of(
                "not json",
                "[1,2,3]",
                "{\"major\":1}",
                "{\"major\":1,\"minor\":0}",
                "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":1,\"type\":999}",
                "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":1,\"type\":\"HELLO\"}",
                "{\"major\":\"1\",\"minor\":0,\"seq\":1,\"issuedAt\":1,\"type\":1}",
                "{\"major\":1,\"minor\":0,\"seq\":\"1\",\"issuedAt\":1,\"type\":1}",
                "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":1.5,\"type\":1}",
                "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":true,\"type\":1}");
    }

    @ParameterizedTest
    @MethodSource("malformedFrames")
    void malformedFramesAreRefusedNotHalfRead(String onTheWire) {
        assertThrows(InvalidFrameException.class, () -> codec.decode(onTheWire));
    }

    /**
     * Jackson's asInt/asLong answer zero for a non-numeric node. Naming the field is the difference
     * between "your frame is malformed here" and a peer that cannot work out why its version read 0.0.
     */
    @Test
    void aNonNumericHeaderFieldNamesItselfInTheRefusal() {
        String onTheWire = "{\"major\":1,\"minor\":0,\"seq\":\"1\",\"issuedAt\":1,\"type\":1}";
        InvalidFrameException failure = assertThrows(InvalidFrameException.class, () -> codec.decode(onTheWire));
        assertTrue(failure.getMessage().contains("seq"), failure.getMessage());
    }

    /**
     * Codes are append-only. A newer peer's frame is not a malformed frame: the caller has to be able to tell
     * the two apart so it can skip the one it does not know and keep the connection.
     */
    @Test
    void anUnknownTypeCodeIsAnIgnoreRatherThanAMalformedEnvelope() {
        String onTheWire = "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":1,\"type\":999}";

        UnknownFrameTypeException skipped =
                assertThrows(UnknownFrameTypeException.class, () -> codec.decode(onTheWire));

        assertEquals(999, skipped.code());
    }

    /**
     * The one code 2.0 removed is the deliberate exception to append-only: skipping it would accept a command
     * dispatch this build can no longer honour, so it stays a protocol violation.
     */
    @Test
    void theTypeCodeRemovedByProtocolTwoIsStillARefusal() {
        String onTheWire = "{\"major\":1,\"minor\":0,\"seq\":1,\"issuedAt\":1,\"type\":6}";

        InvalidFrameException refusal = assertThrows(InvalidFrameException.class, () -> codec.decode(onTheWire));

        assertEquals(InvalidFrameException.class, refusal.getClass(), "code 6 must not take the ignore path");
    }

    /**
     * A nested enum this build does not know is a frame-level refusal: the envelope decoded, so the session is
     * not at fault, and both callers already know what to do with one bad frame (the control plane drops it and
     * counts it; the agent logs it and keeps reading). Nulling the constant instead would hand a consumer a value
     * its switch has no branch for.
     */
    @Test
    void anUnknownNestedEnumIsAFrameRefusalNotAnEnvelopeFailure() {
        String onTheWire = codec.encode(
                ProtocolVersion.CURRENT,
                MsgType.SWARM_SERVICE_ACTION_REQUEST,
                11,
                at,
                Map.of("requestId", "r1", "action", "NOT_A_REAL_ACTION"));

        DecodedFrame decoded = codec.decode(onTheWire);
        assertEquals(MsgType.SWARM_SERVICE_ACTION_REQUEST, decoded.type());
        assertThrows(
                InvalidFrameException.class,
                () -> codec.body(decoded, SwarmServiceActionRequest.class),
                "an unknown enum is one frame's problem, never the session's");
    }

    @Test
    void oversizedFrameIsRefusedBeforeParsing() {
        String huge = "{\"major\":1,\"minor\":0,\"type\":5,\"seq\":1,\"issuedAt\":1,\"body\":\""
                + "x".repeat(FrameCodec.MAX_FRAME_CHARS) + "\"}";
        InvalidFrameException failure = assertThrows(InvalidFrameException.class, () -> codec.decode(huge));
        assertTrue(failure.getMessage().contains("limit"));
    }
}
