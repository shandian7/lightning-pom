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
package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The tenant's build configuration ids, read from the service that owns them.
 *
 * <p>Only the id crosses - an alert names the configuration a failing build belongs to, and nothing else about
 * it is this service's. Reading the shared table directly was tempting and wrong: the rows carry repositories,
 * hooks and sealed secrets, and a second reader would drift from the owner's schema the first time one changes.
 */
@Component
public final class RemoteBuildConfigStore implements BuildConfigStore {

    private static final String SERVICE = "pipeline-build";

    private final RestClient http;

    public RemoteBuildConfigStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://127.0.0.1:18084}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<BuildConfig> list(TenantId tenant) {
        IdView[] answer = http.post()
                .uri("/internal/build-configs/ids")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TenantRef(tenant.value().toString()))
                .retrieve()
                .body(IdView[].class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered a build-configuration read with nothing");
        }
        return java.util.Arrays.stream(answer)
                .map(view -> new BuildConfig(UUID.fromString(view.id())))
                .toList();
    }

    public record TenantRef(String tenant) {}

    public record IdView(String id) {}
}
