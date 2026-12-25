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
package com.lightningpom.core.enroll;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;

/**
 * A published enrollment code. Only the SHA-256 digest of the secret is ever stored, and
 * {@code agentName} is fixed up front so a stolen code cannot be used to enroll a machine under an
 * attacker-chosen name.
 */
public record EnrollmentRecord(
        String digest, TenantId tenant, String agentName, String createdBy, Instant expiresAt, Instant redeemedAt) {

    public EnrollmentRecord {
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentName, "agentName");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean isRedeemed() {
        return redeemedAt != null;
    }
}
