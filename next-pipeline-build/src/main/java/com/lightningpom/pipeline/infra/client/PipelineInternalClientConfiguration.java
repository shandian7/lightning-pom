package com.lightningpom.pipeline.infra.client;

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
public class PipelineInternalClientConfiguration {

    /**
     * The builder carries the base URL, so a shared instance would let the last client configured win;
     * the scope is prototype for the same reason, and every injection point gets its own. The condition
     * keeps a deployment that brings its own builder from ending up with two.
     */
    @Bean
    @Scope("prototype")
    @ConditionalOnMissingBean(RestClient.Builder.class)
    RestClient.Builder remoteRestClientBuilder(@Value("${lightningpom.internal.token:}") String internalToken) {
        return InternalServiceClientBuilders.builderFor(internalToken);
    }
}
