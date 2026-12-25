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
package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The webhook door of one build configuration: the sealed secret a caller must sign with, and who last set it.
 *
 * <p>One hook per configuration - the primary key says so - because a second secret would make "which one
 * signed this" a question the receiver answers by trying both. Rotation is an update of this row, not a
 * second row; clearing it removes the door entirely.
 */
public record BuildHook(TenantId tenant, UUID configId, SealedSecret secret, Instant updatedAt, String updatedBy) {

    public BuildHook {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
    }
}
