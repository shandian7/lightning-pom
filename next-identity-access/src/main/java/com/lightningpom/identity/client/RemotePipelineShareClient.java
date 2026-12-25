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

import com.lightningpom.core.pipeline.PipelineTemplateShare;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The pipeline-build service, reached over its internal door for the template shares. */
public final class RemotePipelineShareClient implements PipelineShareClient {

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineShareClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId.toString());
        body.put("templateId", templateId.toString());
        body.put("granteeTenantId", granteeTenantId.toString());
        return Optional.ofNullable(http.post()
                .uri("/internal/pipeline-share-client/find-by-pair")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(PipelineTemplateShare.class));
    }

    @Override
    public int countForTemplate(UUID tenantId, UUID templateId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId.toString());
        body.put("templateId", templateId.toString());
        Count answer = http.post()
                .uri("/internal/pipeline-share-client/count-for-template")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Count.class);
        return answer == null ? 0 : answer.count();
    }

    @Override
    public PipelineTemplateShare create(PipelineTemplateShare share) {
        return http.post()
                .uri("/internal/pipeline-share-client/create")
                .contentType(MediaType.APPLICATION_JSON)
                .body(share)
                .retrieve()
                .body(PipelineTemplateShare.class);
    }

    public record Count(int count) {}

    @Override
    public String toString() {
        return "RemotePipelineShareClient[" + baseUrl + "]";
    }
}
