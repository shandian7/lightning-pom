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
package com.lightningpom.core.system;

/**
 * The stages an upgrade job moves through, shared by the platform and an agent (upgrade centre P2).
 *
 * <p>The order is the order the executor walks: obtain the package, verify it, hold it ready, apply it,
 * switch the pointer, then prove the new process is healthy. A job that never leaves {@code PENDING} is a
 * job nobody started; a job in {@code HEALTH_CHECK} is the one moment a rollback still saves the install.
 * The terminal stages are distinct on purpose - {@code FAILED} and {@code ROLLED_BACK} are different
 * histories, and a UI that merges them cannot answer "did we go back?".
 */
public enum UpgradeStage {
    PENDING,
    DOWNLOADING,
    VERIFYING,
    STAGED,
    APPLYING,
    SWAPPING,
    HEALTH_CHECK,
    SUCCEEDED,
    FAILED,
    ROLLED_BACK,
    CANCELLED;

    /** Whether a job in this stage is still moving; a settled job is one the UI stops polling. */
    public boolean inFlight() {
        return this != SUCCEEDED && this != FAILED && this != ROLLED_BACK && this != CANCELLED;
    }
}
