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
package com.lightningpom.gateway.routing;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The edge's route table: which service owns each API path pattern.
 *
 * <p>The console is served from this process and speaks same-origin, so every {@code /api/**} call arrives here.
 * A call whose path matches a route is forwarded; one that matches nothing is answered here as
 * {@code UNKNOWN_PATH}. The patterns are evaluated in order, most specific first - an asset path under
 * {@code /api/v1/agents/{id}/...} would otherwise be swallowed by the fleet-list route owned by observability.
 *
 * <p>Where each named service listens is deployment configuration ({@code lightningpom.remote.<service>.url}),
 * the same address every other client uses, so the table holds only ownership. What must not drift silently is
 * the mapping itself, and {@code RestSurfaceInventoryTest} holds its mirror against the controllers' annotations.
 */
@ConfigurationProperties("lightningpom.gateway")
public record GatewayRoutingProperties(List<Route> routes) {

    public GatewayRoutingProperties {
        routes = routes == null ? List.of() : new ArrayList<>(routes);
    }

    /** One entry: a path pattern and the service key that answers it. */
    public record Route(String pattern, String service) {}
}
