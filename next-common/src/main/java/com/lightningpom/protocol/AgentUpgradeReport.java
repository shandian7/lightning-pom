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

import java.util.Objects;

/**
 * Frame 84: the agent reports one upgrade phase. Sent once after the package verifies (STAGED), and
 * again after a restart carrying whatever the helper's result file recorded (ROLLED_BACK / LOCAL_FAILED), so
 * the control plane reads the helper's own outcome instead of inferring it from a version that did not move.
 */
public record AgentUpgradeReport(String upgradeId, AgentUpgradePhase phase, String reason) {

    public static final int MAX_REASON_CHARS = 256;

    public AgentUpgradeReport {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
        Objects.requireNonNull(phase, "phase");
        reason = reason == null ? "" : reason;
        if (reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        WireText.requireNoControl(reason, "reason");
    }

    public static AgentUpgradeReport staged(String upgradeId) {
        return new AgentUpgradeReport(upgradeId, AgentUpgradePhase.STAGED, "");
    }
}
