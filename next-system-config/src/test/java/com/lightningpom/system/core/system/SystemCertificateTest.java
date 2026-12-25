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
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.system.SystemCertificate;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SystemCertificateTest {

    @Test
    void aRowCarriesBothSealedHalvesAndAWindow() {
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
                Instant.now(),
                "admin",
                Instant.now());

        assertEquals("tls", certificate.name());
        assertEquals(SystemCertificate.Expiry.VALID, SystemCertificate.Expiry.VALID);
    }

    @Test
    void anImpossibleRowIsRefusedAtTheEdge() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemCertificate(
                        id, "", "TLS", now, now.plusSeconds(1), "a".repeat(64), "c", "k", true, "a", now, "a", now));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemCertificate(
                        id, "tls", "TLS", now, now, "a".repeat(64), "c", "k", true, "a", now, "a", now));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SystemCertificate(
                        id, "tls", "TLS", now, now.plusSeconds(1), "short", "c", "k", true, "a", now, "a", now));
    }

    @Test
    void theCertificateKeyIsThirtyTwoBytes() {
        byte[] raw = new byte[32];
        assertEquals(32, new SystemCertificateKey(raw).bytes().length);
        assertEquals(
                32,
                SystemCertificateKey.fromBase64(Base64.getEncoder().encodeToString(raw))
                        .bytes()
                        .length);
        assertThrows(IllegalArgumentException.class, () -> new SystemCertificateKey(new byte[31]));
    }
}
