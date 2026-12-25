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
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ListPlatformTenantsUseCase;
import com.lightningpom.identity.core.usecase.CreatePlatformTenantUseCase;
import com.lightningpom.identity.core.usecase.SetTenantStatusUseCase;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform tenant metadata and lifecycle; no tenant business row is returned. */
@RestController
@RequestMapping(path = "/api/v1/platform/tenants", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformTenantController {

    private final ListPlatformTenantsUseCase list;
    private final CreatePlatformTenantUseCase create;
    private final SetTenantStatusUseCase status;
    private final Clock clock;

    public PlatformTenantController(
            ListPlatformTenantsUseCase list,
            CreatePlatformTenantUseCase create,
            SetTenantStatusUseCase status,
            Clock clock) {
        this.list = list;
        this.create = create;
        this.status = status;
        this.clock = clock;
    }

    @GetMapping
    public List<PlatformTenantView> list(
            @AuthenticationPrincipal Principal caller, @RequestParam(name = "q", required = false) String query) {
        return list.list(caller, query).stream().map(PlatformTenantView::of).toList();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public PlatformTenantView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateBody body) {
        TenantId id = create.create(caller, body.displayName(), UUID.fromString(body.ownerUserId()), clock.instant());
        return new PlatformTenantView(id.toString(), body.displayName(), "ACTIVE");
    }

    @PutMapping(path = "/{tenantId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setStatus(
            @AuthenticationPrincipal Principal caller, @PathVariable String tenantId, @RequestBody StatusBody body) {
        status.set(caller, TenantId.parse(tenantId), body.status(), clock.instant());
    }

    public record PlatformTenantView(String tenantId, String displayName, String status) {
        static PlatformTenantView of(TenantRecord tenant) {
            return new PlatformTenantView(
                    tenant.id().toString(),
                    tenant.displayName(),
                    tenant.status().name());
        }
    }

    public record CreateBody(String displayName, String ownerUserId) {}

    public record StatusBody(String status) {}
}
