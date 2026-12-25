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
package com.lightningpom.core.system;

import java.time.Instant;
import java.util.UUID;

/** One platform certificate row; the private key is sealed text, never a field the view exposes. */
public record SystemCertificate(
        UUID id,
        String name,
        String purpose,
        Instant notBefore,
        Instant notAfter,
        String fingerprint,
        String sealedCertificate,
        String sealedPrivateKey,
        boolean enabled,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public SystemCertificate {
        if (id == null || name == null || purpose == null || notBefore == null || notAfter == null) {
            throw new IllegalArgumentException("a certificate needs an id, name, purpose and validity window");
        }
        if (name.isBlank() || name.length() > 128 || purpose.isBlank() || purpose.length() > 64) {
            throw new IllegalArgumentException("certificate name/purpose are outside their bounds");
        }
        if (!notAfter.isAfter(notBefore)) {
            throw new IllegalArgumentException("a certificate must expire after it becomes valid");
        }
        if (fingerprint == null || fingerprint.length() != 64) {
            throw new IllegalArgumentException("a certificate needs a SHA-256 fingerprint");
        }
        if (sealedCertificate == null || sealedPrivateKey == null) {
            throw new IllegalArgumentException("a certificate row needs both sealed halves");
        }
    }

    public enum Expiry {
        VALID,
        EXPIRING_SOON,
        EXPIRED
    }
}
