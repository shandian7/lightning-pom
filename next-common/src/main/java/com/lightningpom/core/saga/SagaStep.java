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
package com.lightningpom.core.saga;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One attempted step of a cross-service saga.
 *
 * <p>The state is the outcome, not the intent: DONE means the forward action committed, COMPENSATED means
 * its inverse committed, and COMPENSATION_FAILED is an operator finding rather than a retry signal. A saga
 * is identified by the caller's operation id, so a replay of the same operation lands on the same rows.
 */
public record SagaStep(UUID sagaId, int step, String operation, String state, Instant at) {

    public static final String DONE = "DONE";
    public static final String COMPENSATED = "COMPENSATED";
    public static final String COMPENSATION_FAILED = "COMPENSATION_FAILED";

    public SagaStep {
        Objects.requireNonNull(sagaId, "sagaId");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(at, "at");
        if (step < 0) {
            throw new IllegalArgumentException("step must not be negative");
        }
    }
}
