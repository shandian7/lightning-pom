package com.lightningpom.gateway.client;

import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.SessionRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The wiring of this module's client package.
 *
 * <p>Every port here is answered by another service: the upgrade ledger belongs to the asset-operations
 * service. The addresses are properties, because the services are deployed separately and an address is a
 * deployment fact rather than a constant in the code.
 */
@Configuration(proxyBeanMethods = false)
public class GatewayClientConfiguration {

    /** The upgrade ledger, as the service that owns it answers. */
    @Bean
    AgentUpgradeReports agentUpgradeReports(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://asset-operations:8080}") String baseUrl) {
        return new RemoteAgentUpgradeReports(builder, baseUrl);
    }

    /**
     * The operator session registry as identity answers it. The gateway is the edge every browser request crosses,
     * so eviction has to be visible here rather than only at whichever service holds the socket.
     */
    @Bean
    SessionRegistry remoteSessionRegistry(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://identity-access:8080}") String baseUrl) {
        return new RemoteSessionRegistry(builder, baseUrl);
    }

    /** The request-level account facts the two gates read, answered by the service that owns the account rows. */
    @Bean
    SessionAccountStateStore remoteSessionAccountStateStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.identity-access.url:http://identity-access:8080}") String baseUrl) {
        return new RemoteSessionAccountStateStore(builder, baseUrl);
    }
}
