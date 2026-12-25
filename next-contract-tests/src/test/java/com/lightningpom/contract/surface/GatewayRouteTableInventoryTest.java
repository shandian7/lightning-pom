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
package com.lightningpom.contract.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * The edge's route table against the controllers' own annotations.
 *
 * <p>The console speaks to one origin, so every API call crosses the access gateway and is forwarded according to
 * that table. A route added to a controller without a matching entry would answer {@code UNKNOWN_PATH} at the edge -
 * the browser sees a working platform except for the one page nobody tried - and a broader pattern quietly claiming
 * a route from another service is the same failure with a wrong answer instead of a missing one. Both are silent,
 * which is why this reads the shipped configuration rather than trusting the list to be maintained.
 *
 * <p>Matching follows the registry's rule - first configured pattern wins - and the controller's package names the
 * owner, so an ordering mistake shows up as a route resolving to the wrong service rather than merely as a gap.
 */
class GatewayRouteTableInventoryTest {

    private static final String GATEWAY_APPLICATION = "../next-access-gateway/src/main/resources/application.yml";

    /** Package fragment to the service that owns its controllers, and therefore its routes. */
    private static final Map<String, String> OWNERS = Map.of(
            "com.lightningpom.identity.controlplane.controller", "identity-access",
            "com.lightningpom.asset.controlplane.controller", "asset-operations",
            "com.lightningpom.pipeline.controlplane.controller", "pipeline-build",
            "com.lightningpom.ai.controlplane.controller", "aigc",
            "com.lightningpom.observability.controlplane.controller", "observability",
            "com.lightningpom.system.controlplane.controller", "system-config",
            "com.lightningpom.audit.controlplane.controller", "audit-service");

    /** The edge's own pages - exact, because the upgrade report pages under the same prefix belong to asset. */
    private static final List<String> LOCAL = List.of("/api/v1/ops/summary", "/api/v1/ops/watch", "/api/v1/ops/usage");

    @Test
    void everyPublicRouteResolvesToTheServiceThatDeclaresIt() throws IOException {
        List<String> table = routeTable();
        assertTrue(table.size() >= 20, "the route table was not read: " + table);

        Set<String> mismatches = new TreeSet<>();
        Set<String> unresolved = new TreeSet<>();
        Set<String> checked = new LinkedHashSet<>();

        for (Class<?> controller : RestSurfaceInventoryTest.controllers()) {
            String owner = ownerOf(controller);
            for (String route : RestSurfaceInventoryTest.routesOf(List.of(controller))) {
                String path = route.substring(route.indexOf(' ') + 1);
                if (!path.startsWith("/api/")) {
                    continue; // internal doors and machine routes are deliberately not forwarded
                }
                if (owner == null) {
                    continue; // the edge's own controllers answer here, not through the table
                }
                checked.add(route);
                String resolved = resolve(table, concrete(path));
                if (resolved == null) {
                    unresolved.add(route);
                } else if (!resolved.equals(owner)) {
                    mismatches.add(route + " -> " + resolved + ", declared in " + owner);
                }
            }
        }

        assertTrue(checked.size() > 100, "too few routes were checked: " + checked.size());
        assertTrue(unresolved.isEmpty(), "routes with no edge entry:\n" + String.join("\n", unresolved));
        assertTrue(mismatches.isEmpty(), "routes forwarded to the wrong service:\n" + String.join("\n", mismatches));
    }

    @Test
    void theEdgeOwnsItsOwnOperationsRoutesAndNeverForwardsThem() throws IOException {
        for (String path : LOCAL) {
            assertEquals(null, resolve(routeTable(), path), "the operations route must not be forwarded: " + path);
        }
    }

    /** First configured pattern that matches, exactly as the registry resolves it. */
    private static String resolve(List<String> table, String concrete) {
        PathContainer path = PathContainer.parsePath(concrete);
        PathPatternParser parser = new PathPatternParser();
        for (String entry : table) {
            String pattern = entry.substring(0, entry.indexOf('|'));
            String service = entry.substring(entry.indexOf('|') + 1);
            if (parser.parse(pattern).matches(path)) {
                return service;
            }
        }
        return null;
    }

    /** Placeholders become a value, so a route path can be matched as the browser sends it. */
    private static String concrete(String path) {
        return path.replaceAll("\\{[^}]+}", "sample");
    }

    private static String ownerOf(Class<?> controller) {
        String packageName = controller.getPackageName();
        for (var entry : OWNERS.entrySet()) {
            if (packageName.equals(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** The shipped table as {@code pattern|service}, in order, straight out of the YAML. */
    private static List<String> routeTable() throws IOException {
        List<PropertySource<?>> documents =
                new YamlPropertySourceLoader().load("application.yml", new FileSystemResource(GATEWAY_APPLICATION));
        List<String> table = new ArrayList<>();
        for (int index = 0; ; index++) {
            Object pattern = value(documents, "lightningpom.gateway.routes[" + index + "].pattern");
            Object service = value(documents, "lightningpom.gateway.routes[" + index + "].service");
            if (pattern == null && service == null) {
                break;
            }
            assertNotNull(pattern, "route " + index + " has no pattern");
            assertNotNull(service, "route " + index + " names no service");
            table.add(pattern + "|" + service);
        }
        return table;
    }

    private static Object value(List<PropertySource<?>> documents, String key) {
        for (PropertySource<?> document : documents) {
            Object value = document.getProperty(key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
