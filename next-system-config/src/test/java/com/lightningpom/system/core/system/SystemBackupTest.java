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
package com.lightningpom.system.core.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.system.SystemBackup;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SystemBackupTest {

    @Test
    void aRecordCarriesTheBackupFacts() {
        SystemBackup backup = new SystemBackup(
                UUID.randomUUID(),
                1,
                Instant.parse("2026-11-16T15:00:00Z"),
                10,
                "a".repeat(64),
                "backups/x.lightningpombak",
                null,
                SystemBackup.Status.READY,
                "admin",
                "nightly");

        assertEquals(SystemBackup.Status.READY, backup.status());
        assertEquals("nightly", backup.note());
    }

    @Test
    void impossibleFactsAreRefusedAtTheEdge() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemBackup(
                        id, 0, now, 10, "a".repeat(64), "p", null, SystemBackup.Status.READY, "a", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemBackup(
                        id, 1, now, -1, "a".repeat(64), "p", null, SystemBackup.Status.READY, "a", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemBackup(id, 1, now, 10, "short", "p", null, SystemBackup.Status.READY, "a", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemBackup(
                        null, 1, now, 10, "a".repeat(64), "p", null, SystemBackup.Status.READY, "a", null));
    }

    @Test
    void aRemoteKeyIsOptionalAndBounded() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        SystemBackup mirrored = new SystemBackup(
                id, 1, now, 10, "a".repeat(64), "p", "backups/x.lightningpombak", SystemBackup.Status.READY, "a", null);
        assertEquals("backups/x.lightningpombak", mirrored.remoteKey());
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemBackup(
                        id, 1, now, 10, "a".repeat(64), "p", "x".repeat(513), SystemBackup.Status.READY, "a", null));
    }

    @Test
    void theKeyIsExactlyThirtyTwoBytesAndBlankMeansDisabled() {
        byte[] raw = new byte[32];
        SystemBackupKey key = new SystemBackupKey(raw);
        assertEquals(32, key.bytes().length);
        assertThrows(IllegalArgumentException.class, () -> new SystemBackupKey(new byte[31]));
        assertNull(SystemBackupKey.fromBase64(""));
        assertEquals(
                32,
                SystemBackupKey.fromBase64(Base64.getEncoder().encodeToString(raw))
                        .bytes()
                        .length);
        assertThrows(IllegalArgumentException.class, () -> SystemBackupKey.fromBase64("not-base64"));
    }
}
