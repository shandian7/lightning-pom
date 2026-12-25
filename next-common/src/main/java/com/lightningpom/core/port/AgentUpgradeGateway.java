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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;

/** The live upgrade conversation with one agent: offer, package bytes, apply. */
public interface AgentUpgradeGateway {

    AgentUpgradeOfferAck offer(AgentRecord agent, AgentUpgradeOffer offer);

    /** Pushes the package and waits for the agent's STAGED report after its own digest/signature checks. */
    AgentUpgradeReport push(AgentRecord agent, AgentUpgradeOffer offer, byte[] packageBytes);

    AgentUpgradeApplyAck apply(AgentRecord agent, String upgradeId);
}
