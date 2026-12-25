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

import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The build-session frames as they cross the wire.
 *
 * <p>The chunk ceiling rests on the same arithmetic the container-log frames measured: a fully escaped
 * 16,000-character chunk must stay under {@link FrameCodec#MAX_FRAME_CHARS}, or one long build line would
 * make the control plane refuse the frame and close the runner's session. The credential's redaction is
 * asserted on the encoded bytes too - the secret crosses the wire once, but a frame dumped to a log must
 * not carry it in the record's own text.
 */
class BuildFramesTest {

    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
    private static final String CONFIG_ID = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";

    private final FrameCodec codec = new FrameCodec();

    private <T> T body(MsgType type, Object payload, Class<T> shape) {
        return codec.body(codec.decode(codec.encode(ProtocolVersion.CURRENT, type, 1, NOW, payload)), shape);
    }

    @Test
    void everyBuildFrameSurvivesARoundTrip() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        BuildOpen open = new BuildOpen(
                "req-1",
                CONFIG_ID,
                7,
                "https://git.example.com/team/app.git",
                "main",
                new BuildAuth("u", "p", null),
                "mvn -B verify",
                BuildOpen.DEFAULT_TIMEOUT_MILLIS,
                sha,
                List.of("target/app.jar", "dist"),
                14);
        assertEquals(open, body(MsgType.BUILD_OPEN, open, BuildOpen.class));

        BuildLogChunk chunk = new BuildLogChunk("req-1", 3, BuildLogStream.STDERR, "héllo\n");
        BuildLogChunk readBack = body(MsgType.BUILD_LOG_CHUNK, chunk, BuildLogChunk.class);
        assertEquals(chunk, readBack);
        assertEquals("héllo\n", readBack.text(), "UTF-8 text survives JSON exactly, accent and newline included");

        BuildEnd end = new BuildEnd("req-1", null, null, false, sha, true);
        assertEquals(end, body(MsgType.BUILD_END, end, BuildEnd.class));

        BuildCancel cancel = new BuildCancel("req-1");
        assertEquals(cancel, body(MsgType.BUILD_CANCEL, cancel, BuildCancel.class));
    }

    @Test
    void aFullyEscapedChunkStaysUnderTheFrameCeiling() {
        String worstCase = "\"".repeat(BuildLogChunk.MAX_TEXT_CHARS);
        BuildLogChunk chunk = new BuildLogChunk("req-1", 1, BuildLogStream.STDOUT, worstCase);
        String encoded = codec.encode(ProtocolVersion.CURRENT, MsgType.BUILD_LOG_CHUNK, 1, NOW, chunk);
        assertTrue(
                encoded.length() <= FrameCodec.MAX_FRAME_CHARS,
                "a worst-case chunk encodes to " + encoded.length() + " chars, ceiling is "
                        + FrameCodec.MAX_FRAME_CHARS);
    }

    @Test
    void anOpenWithoutAuthRoundTripsAsPublic() {
        BuildOpen open = new BuildOpen(
                "req-1", CONFIG_ID, 1, "https://git.example.com/team/app.git", "main", null, "true", 60_000);
        BuildOpen readBack = body(MsgType.BUILD_OPEN, open, BuildOpen.class);
        assertEquals(null, readBack.auth());
    }

    @Test
    void aPrivateKeyAuthSurvivesTheWireWithoutAppearingInItsToString() {
        BuildAuth auth = new BuildAuth("git", null, "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END-----");
        BuildOpen open = new BuildOpen("req-1", CONFIG_ID, 1, "ssh://git@h/p", "main", auth, "true", 60_000);
        BuildOpen readBack = body(MsgType.BUILD_OPEN, open, BuildOpen.class);
        assertEquals(auth, readBack.auth());
        assertTrue(!open.toString().contains("BEGIN OPENSSH"), "the record's own text must not carry the key");
    }
}
