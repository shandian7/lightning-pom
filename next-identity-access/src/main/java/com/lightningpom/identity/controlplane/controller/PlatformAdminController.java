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

import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.usecase.ManagePlatformAdminsUseCase;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform administrators are managed outside tenant roles. */
@RestController
@RequestMapping(path = "/api/v1/platform/admins", produces = MediaType.APPLICATION_JSON_VALUE)
public class PlatformAdminController {

    private final ManagePlatformAdminsUseCase admins;
    private final Clock clock;

    public PlatformAdminController(ManagePlatformAdminsUseCase admins, Clock clock) {
        this.admins = admins;
        this.clock = clock;
    }

    @GetMapping
    public List<AdminView> list(@AuthenticationPrincipal Principal caller) {
        return admins.list(caller).stream()
                .map(id -> new AdminView(id.toString()))
                .toList();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void grant(@AuthenticationPrincipal Principal caller, @RequestBody GrantBody body) {
        admins.grant(caller, UUID.fromString(body.userId()), clock.instant());
    }

    @DeleteMapping(path = "/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal Principal caller, @PathVariable UUID userId) {
        admins.revoke(caller, userId, clock.instant());
    }

    public record AdminView(String userId) {}

    public record GrantBody(String userId) {}
}
