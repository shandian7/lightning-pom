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
package com.lightningpom.identity.client;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

/**
 * The pipeline-build service, reached over HTTP, for the cross-tenant run links.
 */
public final class RemotePipelineCrossTenantLinkClient implements PipelineCrossTenantLinkClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineCrossTenantLinkClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<PipelineCrossTenantLinkSummary> linksByParent(UUID parentTenantId, UUID parentRunId) {
        List<PipelineCrossTenantLinkSummary> links = http.get()
                .uri("/api/v1/pipeline-runs/" + parentRunId + "/cross-tenant-links")
                .header(TENANT_HEADER, parentTenantId.toString())
                .retrieve()
                .body(new ParameterizedTypeReference<List<PipelineCrossTenantLinkSummary>>() {});
        return links == null ? List.of() : links;
    }

    @Override
    public Optional<PipelineCrossTenantLinkSummary> findLinkByChild(UUID childTenantId, UUID childRunId) {
        return Optional.ofNullable(http.get()
                .uri("/api/v1/pipeline-runs/" + childRunId + "/cross-tenant-link")
                .header(TENANT_HEADER, childTenantId.toString())
                .retrieve()
                .body(PipelineCrossTenantLinkSummary.class));
    }

    @Override
    public String toString() {
        return "RemotePipelineCrossTenantLinkClient[" + baseUrl + "]";
    }
}
