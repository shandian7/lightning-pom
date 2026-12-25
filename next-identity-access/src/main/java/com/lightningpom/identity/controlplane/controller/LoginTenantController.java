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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.identity.controlplane.config.LoginTenantProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public, deliberately small tenant list used before credentials are proved. It exposes only configured ids
 * and display names; it never answers which tenants an account belongs to.
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class LoginTenantController {

    private final LoginTenantProperties configured;
    private final TenantStore tenants;

    public LoginTenantController(LoginTenantProperties configured, TenantStore tenants) {
        this.configured = configured;
        this.tenants = tenants;
    }

    @GetMapping("/login/tenants")
    public LoginTenantsView list() {
        // The deployment's own tenant is always offered, first: a single-tenant install signs in here by
        // default, and the choice is the server's to make rather than the client's to hard-code. Its name is
        // left null - display language belongs to the client.
        List<LoginTenantView> offered = new ArrayList<>();
        offered.add(new LoginTenantView(TenantId.STANDALONE.toString(), null, true));
        configured.tenants().stream()
                .map(option -> new LoginTenantView(option.tenant(), option.displayName(), false))
                .filter(option -> tenants.statusOf(TenantId.parse(option.tenant())) == TenantStatus.ACTIVE)
                .filter(option -> tenants.visibilityOf(TenantId.parse(option.tenant()))
                                .orElse(com.lightningpom.core.identity.TenantVisibility.PUBLIC)
                        != com.lightningpom.core.identity.TenantVisibility.HIDDEN)
                .forEach(offered::add);
        return new LoginTenantsView(offered);
    }

    /** A login choice. `standalone` marks the reserved single-tenant entry; `displayName` is null there - the
     *  client renders it in the operator's locale. */
    public record LoginTenantView(String tenant, String displayName, boolean standalone) {}

    public record LoginTenantsView(List<LoginTenantView> tenants) {}
}
