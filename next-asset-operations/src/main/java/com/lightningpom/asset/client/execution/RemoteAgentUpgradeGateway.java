package com.lightningpom.asset.client.execution;

import com.lightningpom.client.execution.ExecutionErrorDecoder;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.core.agent.AgentRecord;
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
            throw ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.offer", failure);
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
            throw ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.push", failure);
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
            throw ExecutionErrorDecoder.upgrade("AgentUpgradeGateway.apply", failure);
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
