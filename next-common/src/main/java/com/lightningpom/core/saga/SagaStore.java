package com.lightningpom.core.saga;

import java.util.List;
import java.util.UUID;

/** Where a saga records what it did, so a crash can be read by an operator and a replay can be deduplicated. */
public interface SagaStore {

    void append(SagaStep step);

    List<SagaStep> steps(UUID sagaId);
}
