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
