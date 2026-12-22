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
