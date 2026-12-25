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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One transition, with the value and threshold that produced it and the instance that evaluated it. This is
 * the table an operator reads after the fact; it is deliberately not the audit chain.
 */
public record AlertEvent(
        UUID id,
        TenantId tenant,
        UUID ruleId,
        String targetKey,
        AlertEventState state,
        String value,
        String threshold,
        boolean dataUntrusted,
        Instant evaluatedAt,
        String evaluatorInstance) {

    public AlertEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(ruleId, "ruleId");
        Objects.requireNonNull(targetKey, "targetKey");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(evaluatedAt, "evaluatedAt");
        Objects.requireNonNull(evaluatorInstance, "evaluatorInstance");
    }
}
