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
package com.lightningpom.platform.controlplane.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/**
 * Fails a cluster boot when the internal service token was forgotten.
 *
 * <p>Standalone leaves {@link InternalServiceTokenFilter} off so an upgrade cannot silently publish a door
 * nobody configured. A cluster deployment has no such excuse: multiple services call each other over
 * {@code /internal/**} and a blank shared token would leave those routes open to anyone on the network.
 * Because the property is declared in the base {@code application.yml} of every control-plane service with
 * an empty default, {@link Environment#containsProperty(String)} distinguishes "a service that owns an
 * internal door but was given no secret" from "an agent or runner that never had one".
 */
@Configuration(proxyBeanMethods = false)
@Profile("cluster")
public final class ClusterInternalTokenGuard {

    public static final String PROPERTY = "lightningpom.internal.token";

    public ClusterInternalTokenGuard(Environment environment) {
        if (!environment.containsProperty(PROPERTY)) {
            return;
        }
        String token = environment.getProperty(PROPERTY);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException(
                    "cluster profile requires LIGHTNINGPOM_INTERNAL_TOKEN (lightningpom.internal.token) to be set "
                            + "on every control-plane service; see SECURITY.md and the deployment runbook");
        }
    }
}
