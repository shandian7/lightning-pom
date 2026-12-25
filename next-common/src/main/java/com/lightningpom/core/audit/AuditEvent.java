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
package com.lightningpom.core.audit;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One fact that happened, before it is placed into the chain. Nothing here is free-form enough to
 * need a JSON codec: the chain hashes fixed fields, so the persisted shape stays a portable set of
 * columns.
 */
public record AuditEvent(
        UUID id, TenantId tenant, String actor, String action, String target, String detail, Instant occurredAt) {

    /**
     * What the chain's {@code detail} column holds in both dialects is VARCHAR(2048); this is one under it,
     * and it is declared here because four use cases used to each carry their own copy of the same number.
     * A longer value is clipped on the way in, so a refusal by a customer machine cannot make the recorded
     * fact disappear - the whole transaction would roll back over it on MySQL, which enforces widths.
     */
    public static final int MAX_DETAIL_CHARS = 2_000;

    public AuditEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(occurredAt, "occurredAt");
        detail = detail == null ? "" : detail;
        target = target == null ? "" : target;
    }

    public static AuditEvent of(
            TenantId tenant, String actor, String action, String target, String detail, Instant occurredAt) {
        return new AuditEvent(UUID.randomUUID(), tenant, actor, action, target, detail, occurredAt);
    }
}
