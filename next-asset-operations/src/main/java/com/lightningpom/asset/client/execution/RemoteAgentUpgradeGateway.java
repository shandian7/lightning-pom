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
package com.lightningpom.asset.client.execution;

import com.lightningpom.client.execution.ExecutionErrorDecoder;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The live agent-upgrade conversation, reached over the access gateway's internal door. */
public final class RemoteAgentUpgradeGateway implements AgentUpgradeGateway {

    private final RestClient http;

    public RemoteAgentUpgradeGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public AgentUpgradeOfferAck offer(AgentRecord agent, AgentUpgradeOffer offer) {
        try {
            return http.post()
                    .uri("/internal/agent-upgrade-gateway/offer")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new OfferRequest(ref(agent), offer))
                    .retrieve()
                    .body(AgentUpgradeOfferAck.class);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.offer", failure));
        }
    }

    @Override
    public AgentUpgradeReport push(AgentRecord agent, AgentUpgradeOffer offer, byte[] packageBytes) {
        try {
            return http.post()
                    .uri("/internal/agent-upgrade-gateway/push")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new PushRequest(ref(agent), offer, packageBytes))
                    .retrieve()
                    .body(AgentUpgradeReport.class);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.push", failure));
        }
    }

    @Override
    public AgentUpgradeApplyAck apply(AgentRecord agent, String upgradeId) {
        try {
            return http.post()
                    .uri("/internal/agent-upgrade-gateway/apply")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ApplyRequest(ref(agent), upgradeId))
                    .retrieve()
                    .body(AgentUpgradeApplyAck.class);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.apply", failure));
        }
    }

    private static RemoteDockerGateway.AgentRef ref(AgentRecord agent) {
        return new RemoteDockerGateway.AgentRef(
                agent.tenant().toString(), agent.id().toString());
    }

    public record OfferRequest(RemoteDockerGateway.AgentRef agent, AgentUpgradeOffer offer) {}

    public record PushRequest(RemoteDockerGateway.AgentRef agent, AgentUpgradeOffer offer, byte[] packageBytes) {}

    public record ApplyRequest(RemoteDockerGateway.AgentRef agent, String upgradeId) {}
}
