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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The wire records' mandatory fields. A frame whose body cannot become its record is refused by the
 * codec, but a record built directly (or one decoded from a body with a null field) used to carry that
 * null into a handshake comparison and fail as a bare NullPointerException in the session pump.
 * Refusing at construction names the field instead.
 */
class RequiredFieldsTest {

    @Test
    void aChallengeAndItsAnswerNeedTheSessionAndTheKeyMaterial() {
        OpaqueBytes bytes = OpaqueBytes.of(new byte[32]);
        assertThrows(NullPointerException.class, () -> new Challenge(null, bytes, 1L));
        assertThrows(NullPointerException.class, () -> new Challenge("s-1", null, 1L));
        assertThrows(NullPointerException.class, () -> new ChallengeAnswer(null, bytes));
        assertThrows(NullPointerException.class, () -> new ChallengeAnswer("s-1", null));
        assertDoesNotThrow(() -> new Challenge("s-1", bytes, Instant.now().getEpochSecond()));
    }

    @Test
    void aCommandResultNamesItsCommandAndBothDigestsEvenWhenItHasNoExitCode() {
        OpaqueBytes digest = OpaqueBytes.of(new byte[32]);
        assertThrows(
                NullPointerException.class,
                () -> new CommandResult(null, null, digest, 0, digest, 0, false, false, false));
        assertThrows(
                NullPointerException.class,
                () -> new CommandResult("c-1", null, null, 0, digest, 0, false, false, false));
        assertDoesNotThrow(
                () -> new CommandResult("c-1", null, digest, 0, digest, 0, false, false, false),
                "an aborted command has no exit code, and that is not a missing field");
    }

    @Test
    void anErrorFrameNeedsItsCodeButItsMessageAndRelatedIdStayOptional() {
        assertThrows(NullPointerException.class, () -> new ErrorFrame(null, "reason", null));
        assertDoesNotThrow(() -> new ErrorFrame(ErrorCode.NOT_FOUND, null, null));
    }

    @Test
    void aHelloAckNeedsTheVersionAndBothIds() {
        assertThrows(NullPointerException.class, () -> new HelloAck(null, "s-1", "agent-1", 15_000L));
        assertThrows(NullPointerException.class, () -> new HelloAck(ProtocolVersion.CURRENT, null, "agent-1", 15_000L));
        assertDoesNotThrow(() -> new HelloAck(ProtocolVersion.CURRENT, "s-1", "agent-1", 15_000L));
    }
}
