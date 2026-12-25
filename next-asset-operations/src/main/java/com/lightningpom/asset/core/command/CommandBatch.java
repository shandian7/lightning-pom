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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One script template fanned out to a bounded set of machines. The batch owns the grouping, the variables it
 * carries and the dispatch lease; every target still uses the existing {@link CommandRun} row and command
 * channel, so there is no second execution model.
 *
 * <p>The variables and secret references are stored on the batch because the dispatcher runs after the request
 * thread and, in a cluster, possibly on another instance. Values are plaintext by definition (what an operator
 * typed); secrets are <em>references</em> to an asset id, never the credential. The audit chain records how
 * many, never what.
 */
public record CommandBatch(
        UUID id,
        TenantId tenant,
        UUID scriptId,
        String requestedBy,
        int targetCount,
        int concurrency,
        long timeoutMillis,
        boolean cancelRequested,
        Instant createdAt,
        Map<String, String> variables,
        Map<String, String> secretRefs,
        String dispatchOwner,
        Instant dispatchLeaseUntil) {

    public static final int MAX_TARGETS = 200;
    public static final int MAX_CONCURRENCY = 10;
    public static final long MAX_TIMEOUT_MILLIS = 1_800_000L;
    public static final int DEFAULT_CONCURRENCY = 4;

    public CommandBatch {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(scriptId, "scriptId");
        Objects.requireNonNull(requestedBy, "requestedBy");
        Objects.requireNonNull(createdAt, "createdAt");
        if (targetCount < 1 || targetCount > MAX_TARGETS) {
            throw new IllegalArgumentException("targetCount must be between 1 and " + MAX_TARGETS);
        }
        if (concurrency < 1 || concurrency > MAX_CONCURRENCY) {
            throw new IllegalArgumentException("concurrency must be between 1 and " + MAX_CONCURRENCY);
        }
        if (timeoutMillis < 1 || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between 1 and " + MAX_TIMEOUT_MILLIS);
        }
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        secretRefs = secretRefs == null ? Map.of() : Map.copyOf(secretRefs);
    }

    /** A batch with no lease yet: the shape {@code create} writes before any dispatcher claims it. */
    public static CommandBatch unleased(
            UUID id,
            TenantId tenant,
            UUID scriptId,
            String requestedBy,
            int targetCount,
            int concurrency,
            long timeoutMillis,
            Instant createdAt,
            Map<String, String> variables,
            Map<String, String> secretRefs) {
        return new CommandBatch(
                id,
                tenant,
                scriptId,
                requestedBy,
                targetCount,
                concurrency,
                timeoutMillis,
                false,
                createdAt,
                variables,
                secretRefs,
                null,
                null);
    }
}
