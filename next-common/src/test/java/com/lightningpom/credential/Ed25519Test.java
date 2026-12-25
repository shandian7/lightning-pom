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
package com.lightningpom.credential;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.lightningpom.protocol.OpaqueBytes;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class Ed25519Test {

    @Test
    void signatureVerifies() {
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        byte[] input = "payload".getBytes(StandardCharsets.UTF_8);
        OpaqueBytes signature = Ed25519.sign(pair.getPrivate(), input);

        assertTrue(Ed25519.verify(publicKey, signature, input));
    }

    @Test
    void tamperedInputOrKeyFails() {
        KeyPair pair = Ed25519.generate();
        KeyPair other = Ed25519.generate();
        byte[] input = "payload".getBytes(StandardCharsets.UTF_8);
        OpaqueBytes signature = Ed25519.sign(pair.getPrivate(), input);
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());

        assertFalse(Ed25519.verify(publicKey, signature, "payload!".getBytes(StandardCharsets.UTF_8)));
        assertFalse(Ed25519.verify(Ed25519.encode(other.getPublic()), signature, input));
    }

    /**
     * The wire shapes a hostile or broken peer sends: a key cut short, hex of the wrong length
     * (including odd length, which {@link OpaqueBytes} rejects outright), a well-formed key beside a
     * nonsense signature, and an empty one. None may throw; all refuse.
     */
    static Stream<Arguments> brokenKeysAndSignatures() {
        OpaqueBytes real = Ed25519.encode(Ed25519.generate().getPublic());
        OpaqueBytes signature =
                Ed25519.sign(Ed25519.generate().getPrivate(), "payload".getBytes(StandardCharsets.UTF_8));
        byte[] truncated = Arrays.copyOfRange(real.bytes(), 0, real.length() - 6);
        return Stream.of(
                arguments(OpaqueBytes.of(truncated), signature),
                arguments(OpaqueBytes.fromHex("00112233445566"), signature),
                arguments(real, OpaqueBytes.fromHex("00112233445566")),
                arguments(real, OpaqueBytes.fromHex("")));
    }

    @ParameterizedTest
    @MethodSource("brokenKeysAndSignatures")
    void garbageOnTheWireIsAFailureNotACrash(OpaqueBytes key, OpaqueBytes signature) {
        assertFalse(Ed25519.verify(key, signature, "payload".getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The signature is 64 bytes, and a forged answer differs from a real one in some of them: walk
     * every byte and flip its low bit. If verify accepts any single-bit flip, the matrix has measured
     * a verifier that is not comparing the whole signature.
     */
    static IntStream signatureBytePositions() {
        return IntStream.range(0, 64);
    }

    @ParameterizedTest
    @MethodSource("signatureBytePositions")
    void flippingAnySingleBitOfTheSignatureBreaksIt(int position) {
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        byte[] input = "payload".getBytes(StandardCharsets.UTF_8);
        OpaqueBytes signature = Ed25519.sign(pair.getPrivate(), input);

        byte[] flipped = signature.bytes();
        flipped[position] ^= 0x01;

        assertFalse(
                Ed25519.verify(publicKey, OpaqueBytes.of(flipped), input),
                "a flip in signature byte " + position + " must not verify");
    }

    @Test
    void answerIsBoundToItsSession() {
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        OpaqueBytes nonce = OpaqueBytes.fromHex("aabbccdd");

        OpaqueBytes answer = Ed25519.sign(pair.getPrivate(), Ed25519.signingInput("session-1", nonce));

        assertTrue(Ed25519.verify(publicKey, answer, Ed25519.signingInput("session-1", nonce)));
        assertFalse(Ed25519.verify(publicKey, answer, Ed25519.signingInput("session-2", nonce)));
        assertFalse(
                Ed25519.verify(publicKey, answer, Ed25519.signingInput("session-1", OpaqueBytes.fromHex("aabbccde"))));
    }
}
