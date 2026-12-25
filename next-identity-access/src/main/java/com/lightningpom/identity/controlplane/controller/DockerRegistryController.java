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

import com.lightningpom.core.Uuids;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.client.AssetClient;
import com.lightningpom.identity.core.identity.UserDirectory;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The private registries a tenant may pull from.
 *
 * <p>Three routes, not four: a changed credential is a delete and a create, so there is no update that could
 * leave a row half-old. The create answer carries the row without its secret; the list carries no ciphertext
 * either, because a caller who may pull does not need to read the envelope.
 *
 * <p>The row itself is the asset-operations service's: it owns the registries and seals the credential, so
 * the create crosses to it through {@link AssetClient}.
 */
@RestController
@RequestMapping("/api/v1/docker-registries")
public class DockerRegistryController {

    private final AssetClient assets;
    private final Clock clock;
    private final UserDirectory users;

    public DockerRegistryController(AssetClient assets, Clock clock, UserDirectory users) {
        this.assets = assets;
        this.clock = clock;
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RegistryView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateRegistry body) {
        DockerRegistry registry = assets.createDockerRegistry(
                caller, caller.tenant(), body.host(), body.username(), body.secret(), clock.instant());
        return view(registry, users.namesOf(List.of(registry.createdBy())));
    }

    @GetMapping
    public PageResult<RegistryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageResult<DockerRegistry> page = assets.pageDockerRegistries(caller, PageRequest.of(current, size));
        Map<String, String> names = users.namesOf(page.records().stream()
                .<String>mapMulti((registry, target) -> target.accept(registry.createdBy()))
                .toList());
        return page.map(registry -> view(registry, names));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        assets.deleteDockerRegistry(caller, Uuids.registry(id), clock.instant());
    }

    private static RegistryView view(DockerRegistry registry, Map<String, String> names) {
        return new RegistryView(
                registry.id(),
                registry.host(),
                registry.username(),
                registry.createdBy(),
                names.get(registry.createdBy()),
                registry.createdAt().toEpochMilli());
    }

    public record CreateRegistry(String host, String username, String secret) {}

    /** The readable name rides beside the id; it is absent when no account answers, and the console keeps the id. */
    public record RegistryView(
            UUID id, String host, String username, String createdBy, String createdByName, long createdAtEpochMillis) {}
}
