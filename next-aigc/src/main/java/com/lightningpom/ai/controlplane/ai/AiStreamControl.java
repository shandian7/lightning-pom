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
package com.lightningpom.ai.controlplane.ai;

/** Cancellation state and active-resource handles for one user chat run. */
public interface AiStreamControl {

    boolean cancelled();

    /** The run closes every registered handle when it is cancelled or finished. Closing must be idempotent. */
    void registerCancellation(AutoCloseable handle);

    /** A control that never cancels, useful for non-interactive callers and tests. */
    AiStreamControl NONE = new AiStreamControl() {
        @Override
        public boolean cancelled() {
            return false;
        }

        @Override
        public void registerCancellation(AutoCloseable handle) {
            // There is no run to cancel. The stream's own try-with-resources still closes normally.
        }
    };
}
