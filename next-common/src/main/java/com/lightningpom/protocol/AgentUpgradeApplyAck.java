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
 * Frame 86: the agent's last answer before it exits. {@code accepted} means the helper is written and
 * the process is about to exit 0; the control plane then watches for a reconnect with a forwarded version. A
 * refusal keeps the running agent alive and names why the install could not start.
 */
public record AgentUpgradeApplyAck(String upgradeId, boolean accepted, String reason) {

    public static final int MAX_REASON_CHARS = 256;

    public AgentUpgradeApplyAck {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
        reason = reason == null ? "" : reason;
        if (reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        WireText.requireNoControl(reason, "reason");
    }

    public static AgentUpgradeApplyAck exiting(String upgradeId) {
        return new AgentUpgradeApplyAck(upgradeId, true, "");
    }

    public static AgentUpgradeApplyAck refuse(String upgradeId, String reason) {
        return new AgentUpgradeApplyAck(upgradeId, false, reason);
    }
}
