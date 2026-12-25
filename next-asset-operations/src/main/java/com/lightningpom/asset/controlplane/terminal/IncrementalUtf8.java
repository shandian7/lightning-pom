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

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Decodes an SSH output stream across read boundaries. A UTF-8 character split between two reads is
 * carried into the next call instead of becoming a replacement character: the terminal renders what
 * the remote shell actually wrote, not one U+FFFD per read boundary.
 *
 * <p>A malformed sequence that can never complete is replaced at flush time, which is the same
 * behaviour the decoder would give for an invalid stream.
 */
final class IncrementalUtf8 {

    private final CharsetDecoder decoder = StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE);
    private final ByteBuffer pending = ByteBuffer.allocate(8);

    String decode(byte[] bytes, int length) {
        ByteBuffer input = ByteBuffer.allocate(pending.position() + length);
        input.put(pending.array(), 0, pending.position());
        input.put(bytes, 0, length);
        input.flip();
        CharBuffer output = CharBuffer.allocate(input.remaining() + 2);
        decoder.decode(input, output, false);
        output.flip();
        pending.clear();
        pending.put(input);
        return output.toString();
    }

    String flush() {
        // The tail must go back through the decoder as end-of-input: decode(..., false) rewinds an
        // incomplete sequence into {@code pending}, and feeding an empty buffer here would silently drop
        // it instead of replacing it with U+FFFD as the class contract promises.
        ByteBuffer tail = ByteBuffer.allocate(pending.position());
        tail.put(pending.array(), 0, pending.position());
        tail.flip();
        CharBuffer output = CharBuffer.allocate(Math.max(4, pending.position()));
        decoder.decode(tail, output, true);
        decoder.flush(output);
        output.flip();
        pending.clear();
        return output.toString();
    }
}
