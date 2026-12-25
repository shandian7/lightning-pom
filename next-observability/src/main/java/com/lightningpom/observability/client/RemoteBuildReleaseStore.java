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
import com.lightningpom.core.build.BuildReleaseBatch;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The recent release batches of one configuration, read from the service that runs them.
 *
 * <p>An alert about a failed release needs to name the batch, not to own it: the rows stay in pipeline-build and the
 * aggregate crosses exactly as written, so the two can never disagree about what a batch was.
 */
@Component
public final class RemoteBuildReleaseStore implements BuildReleaseStore {

    private static final String SERVICE = "pipeline-build";

    private final RestClient http;

    public RemoteBuildReleaseStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://127.0.0.1:18084}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
        BuildReleaseBatch[] answer = http.post()
                .uri("/internal/build-releases/recent-for-config")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ConfigRef(tenant.value().toString(), configId.toString(), limit))
                .retrieve()
                .body(BuildReleaseBatch[].class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered a release read with nothing");
        }
        return List.of(answer);
    }

    public record ConfigRef(String tenant, String configId, int limit) {}
}
