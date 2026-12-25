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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The live agent-upgrade conversation (offer, package bytes, apply), as the asset-operations service
 * reaches the machine through the gateway that holds its live session.
 */
@RestController
@RequestMapping("/internal/agent-upgrade-gateway")
public class AgentUpgradeGatewayInternalController {

    private final AgentUpgradeGateway upgrades;
    private final AgentStore agents;

    public AgentUpgradeGatewayInternalController(AgentUpgradeGateway upgrades, AgentStore agents) {
        this.upgrades = upgrades;
        this.agents = agents;
    }

    /** Offers one signed package to the agent. */
    @PostMapping("/offer")
    public AgentUpgradeOfferAck offer(@RequestBody OfferRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return upgrades.offer(agent, request.offer());
    }

    /** Pushes the package bytes and waits for the agent's STAGED report. */
    @PostMapping("/push")
    public AgentUpgradeReport push(@RequestBody PushRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return upgrades.push(agent, request.offer(), request.packageBytes());
    }

    /** Applies one staged upgrade. */
    @PostMapping("/apply")
    public AgentUpgradeApplyAck apply(@RequestBody ApplyRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return upgrades.apply(agent, request.upgradeId());
    }

    /** One package offer. */
    public record OfferRequest(InternalAgentRef agent, AgentUpgradeOffer offer) {}

    /** One package push: the offer the agent accepted and the signed bytes. */
    public record PushRequest(InternalAgentRef agent, AgentUpgradeOffer offer, byte[] packageBytes) {}

    /** One staged upgrade to apply. */
    public record ApplyRequest(InternalAgentRef agent, String upgradeId) {}
}
