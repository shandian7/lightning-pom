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
package com.lightningpom.protocol;

import java.util.Base64;
import java.util.Objects;

/**
 * A run of bytes carried as standard base64, for the frames whose payload is bulk content.
 *
 * <p>{@link OpaqueBytes} is hex and hex is honest about what it holds — a key, a signature, a digest, all
 * short. A 128 KiB file block in hex would cost two characters per byte, and the frame cap is a character
 * budget, so the choice here is a size question rather than a style one: base64 carries the same bytes in
 * four characters per three, which is what leaves room under {@code FrameCodec.MAX_FRAME_CHARS}.
 *
 * <p>{@code toString()} reports only the length, the same reason {@code OpaqueBytes} does it: file content
 * must not end up in a log line because somebody logged a frame.
 */
public record Base64Bytes(String base64) {

    public Base64Bytes {
        Objects.requireNonNull(base64, "base64");
        if (base64.length() % 4 != 0) {
            throw new IllegalArgumentException("base64 length must be a multiple of four");
        }
        int padding = base64.endsWith("==") ? 2 : base64.endsWith("=") ? 1 : 0;
        for (int index = 0; index < base64.length() - padding; index++) {
            if (!isBase64Char(base64.charAt(index))) {
                throw new IllegalArgumentException("not a base64 character at index " + index);
            }
        }
    }

    public static Base64Bytes of(byte[] value) {
        Objects.requireNonNull(value, "value");
        return new Base64Bytes(Base64.getEncoder().encodeToString(value));
    }

    public static Base64Bytes ofBase64(String encoded) {
        return new Base64Bytes(encoded);
    }

    public byte[] bytes() {
        return Base64.getDecoder().decode(base64);
    }

    /**
     * Decoded length, without decoding: the frame layer asks this on every chunk to check the block is the
     * size the transfer negotiated, and allocating the block twice to answer the question would be silly.
     */
    public int length() {
        int padding = 0;
        if (base64.endsWith("==")) {
            padding = 2;
        } else if (base64.endsWith("=")) {
            padding = 1;
        }
        return base64.length() / 4 * 3 - padding;
    }

    private static boolean isBase64Char(char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '+' || c == '/';
    }

    @Override
    public String toString() {
        return "Base64Bytes[" + length() + " bytes]";
    }
}
