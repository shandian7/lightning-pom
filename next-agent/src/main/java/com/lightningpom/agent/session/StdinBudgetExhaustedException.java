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
package com.lightningpom.agent.session;

/**
 * The stdin queue's own capacity answer, typed so {@code dockerFailure} answers it as its own code instead of
 * the engine-unavailable default - the engine is fine here; it is the queue that never drained.
 */
final class StdinBudgetExhaustedException extends RuntimeException {

    StdinBudgetExhaustedException() {
        super("the exec session's stdin budget (" + ActiveExecState.STDIN_MAX_ITEMS + " writes, "
                + ActiveExecState.STDIN_MAX_BYTES + " bytes queued) is exhausted; ending the session");
    }
}
