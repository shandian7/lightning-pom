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

import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The container-log frames as they cross the wire.
 *
 * <p>The chunk ceiling is the number the whole streaming design rests on: the engine can emit a long line, and
 * one frame over {@link FrameCodec#MAX_FRAME_CHARS} makes the control plane refuse the frame and close the
 * session - taking the machine's commands and transfers with it. The arithmetic is measured by encoding rather
 * than counted on paper, because JSON escaping is what makes a 16,000-character limit safe.
 */
class DockerLogFramesTest {

    private static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

    private final FrameCodec codec = new FrameCodec();

    @Test
    void everyLogFrameSurvivesARoundTrip() {
        DockerLogOpen open = new DockerLogOpen("req-1", "web-1", 200, true);
        assertEquals(open, body(MsgType.DOCKER_LOG_OPEN, open, DockerLogOpen.class));

        DockerLogChunk chunk = new DockerLogChunk("req-1", 3, "héllo\n");
        DockerLogChunk readBack = body(MsgType.DOCKER_LOG_CHUNK, chunk, DockerLogChunk.class);
        assertEquals(chunk, readBack);
        assertEquals("héllo\n", readBack.text(), "UTF-8 text survives JSON exactly, accent and newline included");

        DockerLogClose close = new DockerLogClose("req-1", DockerLogCloseReason.CANCELLED);
        assertEquals(close, body(MsgType.DOCKER_LOG_CLOSE, close, DockerLogClose.class));

        DockerLogCancel cancel = new DockerLogCancel("req-1");
        assertEquals(cancel, body(MsgType.DOCKER_LOG_CANCEL, cancel, DockerLogCancel.class));
    }

    /**
     * The worst case is not 16,000 bytes but 16,000 control characters, each escaped to a six-character unicode
     * escape in the body. That still has to leave the header and JSON punctuation under the session's ceiling
     * with room to spare; if this fails, {@link DockerLogChunk#MAX_TEXT_CHARS} is the number to lower.
     */
    @Test
    void theWidestChunkStillFitsOneFrameWithHeadroom() {
        DockerLogChunk chunk = new DockerLogChunk("req-1", 1, "\u0001".repeat(DockerLogChunk.MAX_TEXT_CHARS));
        String frame = codec.encode(ProtocolVersion.CURRENT, MsgType.DOCKER_LOG_CHUNK, 1, NOW, chunk);

        assertTrue(
                frame.length() < FrameCodec.MAX_FRAME_CHARS,
                "a maximal chunk is " + frame.length() + " characters of a " + FrameCodec.MAX_FRAME_CHARS
                        + " character frame");
        assertTrue(
                FrameCodec.MAX_FRAME_CHARS - frame.length() > 1_024,
                "and it leaves headroom rather than one spare character");
    }

    private <T> T body(MsgType type, Object body, Class<T> bodyType) {
        DecodedFrame frame = codec.decode(codec.encode(ProtocolVersion.CURRENT, type, 1, NOW, body));
        assertEquals(type, frame.type());
        return codec.body(frame, bodyType);
    }
}
