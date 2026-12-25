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

import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * The route table, parsed once and answered per request.
 *
 * <p>Matching is first-match-wins in the configured order, so an entry that shadows a broader one must be written
 * above it; the configuration's own comments and the inventory test both hold that ordering to the light. A path
 * that matches nothing is not an error here - it falls through to the edge's {@code UNKNOWN_PATH} answer, which is
 * what tells an API client "no such route" rather than forwarding it to a service that has no such controller.
 */
@Configuration
@EnableConfigurationProperties(GatewayRoutingProperties.class)
public class GatewayRouteRegistry {

    private static final String REMOTE_URL = "lightningpom.remote.";

    private final List<Compiled> routes;
    private final Environment environment;

    public GatewayRouteRegistry(GatewayRoutingProperties properties, Environment environment) {
        this.environment = environment;
        PathPatternParser parser = new PathPatternParser();
        this.routes = properties.routes().stream()
                .map(route -> new Compiled(parser.parse(route.pattern()), route.service()))
                .toList();
    }

    /** Where the path goes, and to which service's base URL. */
    public record Target(String baseUrl, String service) {}

    /**
     * The target for an API path. Paths outside {@code /api/} are never routed: the shell, the actuator, the
     * gateway's own operations page and the machine sockets all live here.
     *
     * <p>The gateway's own API routes ({@code /api/v1/ops/**}) are excluded even though they match the catch-all,
     * because answering them is this process's job; a route added here must be added above that exclusion rather
     * than silently shadowed by another service's broader pattern.
     */
    public Optional<Target> targetFor(String path) {
        if (path == null || !path.startsWith("/api/")) {
            return Optional.empty();
        }
        PathContainer candidate = PathContainer.parsePath(path);
        for (PathPattern local : LOCAL) {
            if (local.matches(candidate)) {
                return Optional.empty();
            }
        }
        for (Compiled route : routes) {
            if (route.pattern.matches(candidate)) {
                String baseUrl = environment.getProperty(REMOTE_URL + route.service() + ".url");
                if (baseUrl == null) {
                    throw new IllegalStateException(
                            "the gateway route table names a service with no configured address: " + route.service());
                }
                return Optional.of(new Target(baseUrl, route.service()));
            }
        }
        return Optional.empty();
    }

    /** The WebSocket paths, which the HTTP forwarder must not claim: they are bridged frame by frame instead. */
    public boolean isWebSocketPath(String path) {
        return WS_TERMINAL.matches(PathContainer.parsePath(path));
    }

    private static final PathPattern WS_TERMINAL = new PathPatternParser().parse("/api/v1/assets/*/terminal");

    /**
     * This process's own operator routes; the forwarder never claims them. Exact rather than {@code /ops/**}
     * because the upgrade report pages under the same prefix belong to asset-operations.
     */
    private static final List<PathPattern> LOCAL = List.of(
            new PathPatternParser().parse("/api/v1/ops/summary"),
            new PathPatternParser().parse("/api/v1/ops/watch"),
            new PathPatternParser().parse("/api/v1/ops/usage"));

    private record Compiled(PathPattern pattern, String service) {}
}
