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
package com.lightningpom.protocol;

/**
 * How far one agent upgrade has got, as a stage name and a percentage (upgrade centre P2).
 *
 * <p>{@code AGENT_UPGRADE_REPORT} remains the phase verdict - the fact the ledger records. This frame is the
 * in-between signal: pushing a quarter-gibibyte package takes minutes, and without it the progress row sits
 * still until the attempt is suddenly over. The stage is a name rather than a shared enum because the wire
 * module cannot see the core's {@code UpgradeStage}; the control plane maps the names it accepts and refuses
 * anything else.
 *
 * <p>It carries the attempt id so a bare percentage can never be folded into the wrong job.
 */
public record AgentUpgradeProgress(String upgradeId, String stage, int percent, String detail) {

    public AgentUpgradeProgress {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be 0..100");
        }
    }
}
