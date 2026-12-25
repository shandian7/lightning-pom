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
 * Frame 83: the agent's answer to an offer, before any package byte moves. A refusal names the
 * agent's own reason — no local anchor, a key copy that does not match it, no helper for this platform, a
 * version below the floor — because only the machine can tell those apart, and a cheap refusal here is the
 * whole point of deciding at the open.
 */
public record AgentUpgradeOfferAck(String upgradeId, boolean accepted, String reason) {

    public static final int MAX_REASON_CHARS = 256;

    public AgentUpgradeOfferAck {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
        reason = reason == null ? "" : reason;
        if (reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        WireText.requireNoControl(reason, "reason");
    }

    public static AgentUpgradeOfferAck accept(String upgradeId) {
        return new AgentUpgradeOfferAck(upgradeId, true, "");
    }

    public static AgentUpgradeOfferAck refuse(String upgradeId, String reason) {
        return new AgentUpgradeOfferAck(upgradeId, false, reason);
    }
}
