package com.lightningpom.identity.config;

import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.identity.client.AssetClient;
import com.lightningpom.identity.client.GitRepositoryClient;
import com.lightningpom.identity.client.PipelineClient;
import com.lightningpom.identity.client.PipelineCrossTenantLinkClient;
import com.lightningpom.identity.client.PipelineRunClient;
import com.lightningpom.identity.client.PipelineShareClient;
import com.lightningpom.identity.client.RemoteAgentSessionCloser;
import com.lightningpom.identity.client.RemoteAssetClient;
import com.lightningpom.identity.client.RemoteGitRepositoryClient;
import com.lightningpom.identity.client.RemotePipelineClient;
import com.lightningpom.identity.client.RemotePipelineCrossTenantLinkClient;
import com.lightningpom.identity.client.RemotePipelineRunClient;
import com.lightningpom.identity.client.RemotePipelineShareClient;
import com.lightningpom.identity.client.RemoteTenantVariableClient;
import com.lightningpom.identity.client.RemoteTerminalSessionCloser;
import com.lightningpom.identity.client.TenantVariableClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.web.client.RestClient;

/**
 * The wiring of identity's client contracts: every other service it reaches, over each service's internal
 * door. Addresses are deployment properties; a service that is not listed keeps the documented default so
 * a single-host development layout works without configuration.
 */
@Configuration(proxyBeanMethods = false)
public class IdentityClientConfiguration {

    /** One builder per client: the base URL belongs to the client, so a shared instance would let the last win. */
    @Bean
    @Scope("prototype")
    @ConditionalOnMissingBean(RestClient.Builder.class)
    RestClient.Builder identityRestClientBuilder(
            @org.springframework.beans.factory.annotation.Value("${lightningpom.internal.token:}")
                    String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(
                    new com.lightningpom.platform.controlplane.security.InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }

    @Bean
    AssetClient assetClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://asset-operations:8080}") String baseUrl) {
        return new RemoteAssetClient(builder, baseUrl);
    }

    @Bean
    GitRepositoryClient gitRepositoryClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        return new RemoteGitRepositoryClient(builder, baseUrl);
    }

    @Bean
    PipelineClient pipelineClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        return new RemotePipelineClient(builder, baseUrl);
    }

    @Bean
    PipelineRunClient pipelineRunClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        return new RemotePipelineRunClient(builder, baseUrl);
    }

    @Bean
    PipelineCrossTenantLinkClient pipelineCrossTenantLinkClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        return new RemotePipelineCrossTenantLinkClient(builder, baseUrl);
    }

    @Bean
    PipelineShareClient pipelineShareClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        return new RemotePipelineShareClient(builder, baseUrl);
    }

    @Bean
    TenantVariableClient tenantVariableClient(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://system-config:8080}") String baseUrl) {
        return new RemoteTenantVariableClient(builder, baseUrl);
    }

    @Bean
    AgentSessionCloser agentSessionCloser(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://access-gateway:8080}") String baseUrl) {
        return new RemoteAgentSessionCloser(builder, baseUrl);
    }

    @Bean
    TerminalSessionCloser terminalSessionCloser(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.asset-operations.url:http://asset-operations:8080}") String baseUrl) {
        return new RemoteTerminalSessionCloser(builder, baseUrl);
    }
}
