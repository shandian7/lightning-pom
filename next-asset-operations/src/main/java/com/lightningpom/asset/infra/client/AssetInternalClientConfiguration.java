package com.lightningpom.asset.infra.client;

import com.lightningpom.platform.controlplane.security.InternalServiceClientBuilders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.web.client.RestClient;

/**
 * The internal-call {@link RestClient.Builder} for this service's outbound peers.
 *
 * <p>It lives in an adapter package rather than beside the {@code .client} port contracts on purpose: the
 * layered-architecture rule lets a core port be read by adapters and applications, but not the reverse, and
 * stamping the deployment's shared service token on a request is infrastructure wiring rather than a contract.
 */
@Configuration(proxyBeanMethods = false)
public class AssetInternalClientConfiguration {

    /** One builder per client: the base URL belongs to the client, so a shared instance would let the last win. */
    @Bean
    @Scope("prototype")
    @ConditionalOnMissingBean(RestClient.Builder.class)
    RestClient.Builder assetRestClientBuilder(@Value("${lightningpom.internal.token:}") String internalToken) {
        return InternalServiceClientBuilders.builderFor(internalToken);
    }
}
