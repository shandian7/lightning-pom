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
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

public record PipelineConcurrencyPolicy(
        UUID tenantId,
        Scope scope,
        String scopeKey,
        int maxActiveRuns,
        int maxActiveStages,
        int weight,
        long version,
        String updatedBy,
        Instant updatedAt) {

    public static final UUID GLOBAL_TENANT = new UUID(0, 0);

    public enum Scope {
        TENANT,
        DEFINITION,
        GLOBAL
    }

    public PipelineConcurrencyPolicy {
        if (scope == null || scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("policy scope and key are required");
        }
        if (maxActiveRuns < 1 || maxActiveStages < 1 || weight < 1 || weight > 100) {
            throw new IllegalArgumentException("policy limits and weight are outside their supported range");
        }
        if (version < 1 || updatedBy == null || updatedAt == null) {
            throw new IllegalArgumentException("policy version and audit fields are required");
        }
    }

    public static PipelineConcurrencyPolicy defaults(UUID tenantId, Scope scope, String scopeKey) {
        return new PipelineConcurrencyPolicy(
                tenantId,
                scope,
                scopeKey,
                scope == Scope.GLOBAL ? 500 : 50,
                scope == Scope.GLOBAL ? 2000 : 200,
                1,
                1,
                "system",
                Instant.EPOCH);
    }
}
