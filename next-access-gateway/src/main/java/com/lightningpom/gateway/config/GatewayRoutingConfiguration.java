package com.lightningpom.gateway.config;

import com.lightningpom.gateway.routing.GatewayProxyFilter;
import com.lightningpom.gateway.routing.GatewayRouteRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The edge's forwarder. Declared here rather than component-scanned because a {@code Filter} bean is registered with
 * the servlet container by default; this one belongs inside the security chain, after authorization, so an
 * unauthenticated call is answered 401 before any bytes are forwarded.
 */
@Configuration(proxyBeanMethods = false)
public class GatewayRoutingConfiguration {

    @Bean
    GatewayProxyFilter gatewayProxyFilter(GatewayRouteRegistry routes) {
        return new GatewayProxyFilter(routes);
    }
}
