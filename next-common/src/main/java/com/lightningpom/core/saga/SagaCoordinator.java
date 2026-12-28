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

import com.lightningpom.core.failure.Failures;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Runs forward actions in order and compensates the committed ones in reverse when a later action fails.
 *
 * <p>This is the mechanism, not the policy: a caller decides which actions are compensatable and supplies
 * an inverse for each. An action that has no inverse must not be put in a saga - pretending it has one is
 * worse than failing loudly, which is why the constructor refuses a null compensation. Every attempt is
 * written to the store before the chain moves on, so an operator can see where a multi-service write stopped.
 *
 * <p>Compensation failures are recorded and the original failure is rethrown: a saga never reports success
 * when an inverse could not be applied, and it never replaces the cause with the cleanup error.
 */
public final class SagaCoordinator {

    /** One forward action and the inverse that undoes it. */
    public record Action(String name, Runnable forward, Runnable compensate) {

        public Action {
            Objects.requireNonNull(name, "saga action needs a name");
            Objects.requireNonNull(forward, "saga action needs a forward step");
            Objects.requireNonNull(compensate, "a compensatable action needs an inverse; fail loudly instead");
        }
    }

    private final SagaStore store;
    private final Clock clock;

    public SagaCoordinator(SagaStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void run(UUID sagaId, List<Action> actions) {
        List<Action> committed = new ArrayList<>();
        // Each append takes the next ledger position: a forward attempt and its compensating attempt are
        // two rows of the same saga, so (sagaId, step) stays a unique key in the store.
        int[] position = {0};
        try {
            for (Action action : actions) {
                action.forward().run();
                store.append(step(sagaId, position[0]++, action.name(), SagaStep.DONE));
                committed.add(action);
            }
        } catch (RuntimeException failure) {
            for (int i = committed.size() - 1; i >= 0; i -= 1) {
                Action action = committed.get(i);
                try {
                    action.compensate().run();
                    store.append(step(sagaId, position[0]++, action.name(), SagaStep.COMPENSATED));
                } catch (RuntimeException compensationFailure) {
                    store.append(step(sagaId, position[0]++, action.name(), SagaStep.COMPENSATION_FAILED));
                    failure.addSuppressed(compensationFailure);
                }
            }
            Failures.rethrow(failure);
        }
    }

    /** What the ledger recorded for this saga so far; an operator sees where a cross-service write stopped. */
    public List<SagaStep> steps(UUID sagaId) {
        return store.steps(sagaId);
    }

    private SagaStep step(UUID sagaId, int position, String name, String state) {
        return new SagaStep(sagaId, position, name, state, clock.instant());
    }
}
