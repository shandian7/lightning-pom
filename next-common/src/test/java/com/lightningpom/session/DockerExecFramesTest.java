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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The interactive-exec frames as they cross the wire.
 *
 * <p>The output and input ceilings are the frame-budget argument this design rests on: sixteen thousand control
 * characters escape to six characters each, still leaving room under {@link FrameCodec#MAX_FRAME_CHARS}. The
 * open's total is measured too, because argv is the one list whose length the control plane chooses.
 */
class DockerExecFramesTest {

    private static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

    private final FrameCodec codec = new FrameCodec();

    @Test
    void everyExecFrameSurvivesARoundTrip() {
        DockerExecOpen open =
                new DockerExecOpen("req-1", "web-1", List.of("sh", "-c", "printf '%s' \"héllo\""), "1000:1000");
        assertEquals(open, body(MsgType.DOCKER_EXEC_OPEN, open, DockerExecOpen.class));

        DockerExecOutput stdout = new DockerExecOutput("req-1", DockerExecStream.STDOUT, "héllo\n");
        assertEquals(stdout, body(MsgType.DOCKER_EXEC_OUTPUT, stdout, DockerExecOutput.class));
        DockerExecOutput stderr = new DockerExecOutput("req-1", DockerExecStream.STDERR, "oops\n");
        assertEquals(stderr, body(MsgType.DOCKER_EXEC_OUTPUT, stderr, DockerExecOutput.class));

        DockerExecInput input = new DockerExecInput("req-1", "\u001b[A\n");
        assertEquals(input, body(MsgType.DOCKER_EXEC_INPUT, input, DockerExecInput.class));

        DockerExecClose close = new DockerExecClose("req-1");
        assertEquals(close, body(MsgType.DOCKER_EXEC_CLOSE, close, DockerExecClose.class));

        DockerExecExit exit = new DockerExecExit("req-1", 137);
        assertEquals(exit, body(MsgType.DOCKER_EXEC_EXIT, exit, DockerExecExit.class));

        DockerExecCancel cancel = new DockerExecCancel("req-1");
        assertEquals(cancel, body(MsgType.DOCKER_EXEC_CANCEL, cancel, DockerExecCancel.class));
    }

    @Test
    void theWidestOutputStillFitsOneFrameWithHeadroom() {
        DockerExecOutput output = new DockerExecOutput(
                "req-1", DockerExecStream.STDERR, "\u0001".repeat(DockerExecOutput.MAX_TEXT_CHARS));
        String frame = codec.encode(ProtocolVersion.CURRENT, MsgType.DOCKER_EXEC_OUTPUT, 1, NOW, output);

        assertTrue(
                frame.length() < FrameCodec.MAX_FRAME_CHARS,
                "a maximal output is " + frame.length() + " characters of a " + FrameCodec.MAX_FRAME_CHARS
                        + " character frame");
        assertTrue(
                FrameCodec.MAX_FRAME_CHARS - frame.length() > 1_024,
                "and it leaves headroom rather than one spare character");
    }

    @Test
    void theWidestCommandAlsoFitsOneFrame() {
        String escaped = "\u0001".repeat(4_000);
        List<String> command = List.of(escaped, escaped, escaped, "\u0001".repeat(4_000));
        DockerExecOpen open = new DockerExecOpen("req-1", "web-1", command, "x".repeat(256));
        String frame = codec.encode(ProtocolVersion.CURRENT, MsgType.DOCKER_EXEC_OPEN, 1, NOW, open);

        assertTrue(
                frame.length() < FrameCodec.MAX_FRAME_CHARS,
                "a maximal open is " + frame.length() + " characters of a " + FrameCodec.MAX_FRAME_CHARS
                        + " character frame");
        assertTrue(
                FrameCodec.MAX_FRAME_CHARS - frame.length() > 1_024,
                "the argument ceiling is computed against escaped JSON, not raw characters");
    }

    private <T> T body(MsgType type, Object body, Class<T> bodyType) {
        DecodedFrame frame = codec.decode(codec.encode(ProtocolVersion.CURRENT, type, 1, NOW, body));
        assertEquals(type, frame.type());
        return codec.body(frame, bodyType);
    }
}
