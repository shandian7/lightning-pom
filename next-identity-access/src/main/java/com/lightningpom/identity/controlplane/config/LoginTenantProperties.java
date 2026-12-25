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
package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.TenantId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The tenants an anonymous sign-in card may offer. This is deployment metadata, not an account's memberships:
 * the authenticated {@code /tenants} endpoint remains the only source of "my tenants".
 */
@ConfigurationProperties(prefix = "lightningpom.login")
public record LoginTenantProperties(List<Option> tenants) {

    public LoginTenantProperties {
        tenants = tenants == null ? List.of() : List.copyOf(tenants);
        long distinct = tenants.stream().map(Option::tenant).distinct().count();
        if (distinct != tenants.size()) {
            throw new IllegalArgumentException("lightningpom.login.tenants contains duplicate tenant ids");
        }
    }

    /** A configured id and the name the sign-in selector shows for it. */
    public record Option(String tenant, String displayName) {
        public Option {
            TenantId.parse(tenant);
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("lightningpom.login.tenants display-name is required");
            }
        }
    }
}
