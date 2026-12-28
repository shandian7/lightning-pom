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

import com.lightningpom.agent.upgrade.AgentUpgradeWorker;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.MsgType;

/** Answers one self-upgrade offer or apply frame, or refuses it when no local anchor was configured. */
final class AgentUpgradeFrames {

    private final AgentUpgradeWorker upgrade;
    private final AgentFrameSender sender;

    AgentUpgradeFrames(AgentUpgradeWorker upgrade, AgentFrameSender sender) {
        this.upgrade = upgrade;
        this.sender = sender;
    }

    void offer(AgentUpgradeOffer offer) {
        if (upgrade != null) {
            upgrade.handleOffer(offer);
        } else {
            sender.send(
                    MsgType.AGENT_UPGRADE_OFFER_ACK,
                    AgentUpgradeOfferAck.refuse(offer.upgradeId(), "self-upgrade is not configured"));
        }
    }

    void apply(AgentUpgradeApply apply) {
        if (upgrade != null) {
            upgrade.handleApply(apply);
        } else {
            sender.send(
                    MsgType.AGENT_UPGRADE_APPLY_ACK,
                    AgentUpgradeApplyAck.refuse(apply.upgradeId(), "self-upgrade is not configured"));
        }
    }
}
