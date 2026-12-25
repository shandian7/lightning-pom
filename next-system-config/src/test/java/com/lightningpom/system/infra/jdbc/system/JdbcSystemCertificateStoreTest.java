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
package com.lightningpom.system.infra.jdbc.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.system.SystemCertificate;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcSystemCertificateStoreTest {

    @Test
    void aCertificateRoundTripsThroughTheStore(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("certs.db"))) {
            JdbcSystemCertificateStore store = new JdbcSystemCertificateStore(fixture.jdbc());
            SystemCertificate certificate = new SystemCertificate(
                    UUID.randomUUID(),
                    "tls",
                    "TLS",
                    Instant.parse("2026-01-01T00:00:00Z"),
                    Instant.parse("2027-01-01T00:00:00Z"),
                    "a".repeat(64),
                    "sealed-cert",
                    "sealed-key",
                    true,
                    "admin",
                    Instant.parse("2026-01-01T00:00:00Z"),
                    "admin",
                    Instant.parse("2026-01-01T00:00:00Z"));
            store.create(certificate);

            assertEquals(1, store.list().size());
            SystemCertificate read = store.find(certificate.id()).orElseThrow();
            assertEquals(certificate.fingerprint(), read.fingerprint());
            assertEquals("sealed-key", read.sealedPrivateKey());

            store.delete(certificate.id());
            assertTrue(store.find(certificate.id()).isEmpty());
            assertTrue(store.list().isEmpty());
        }
    }
}
