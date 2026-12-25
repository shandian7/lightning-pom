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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The pipeline-build service, reached over HTTP.
 *
 * <p>The base URL is a property: the two services are deployed separately and the address is a deployment
 * fact rather than a constant in the code. The caller's identity travels as headers, because the owning
 * service is the one that authorizes a grant.
 */
public final class RemotePipelineClient implements PipelineClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<PipelineDefinitionSummary> findDefinition(UUID tenantId, UUID definitionId) {
        return Optional.ofNullable(http.get()
                .uri("/api/v1/pipeline-definitions/" + definitionId)
                .header(TENANT_HEADER, tenantId.toString())
                .retrieve()
                .body(PipelineDefinitionSummary.class));
    }

    @Override
    public Optional<PipelineTemplateSummary> findTemplate(UUID tenantId, UUID templateId) {
        return Optional.ofNullable(http.get()
                .uri("/api/v1/pipeline-templates/" + templateId)
                .header(TENANT_HEADER, tenantId.toString())
                .retrieve()
                .body(PipelineTemplateSummary.class));
    }

    @Override
    public void requirePortableTemplate(UUID tenantId, UUID templateId) {
        http.get()
                .uri("/api/v1/pipeline-templates/" + templateId + "/portability")
                .header(TENANT_HEADER, tenantId.toString())
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public int portableTemplateSizeBytes(UUID tenantId, UUID templateId) {
        TemplateSize size = http.get()
                .uri("/api/v1/pipeline-templates/" + templateId + "/portable-size")
                .header(TENANT_HEADER, tenantId.toString())
                .retrieve()
                .body(TemplateSize.class);
        return size == null ? 0 : size.bytes();
    }

    @Override
    public PipelineGrant createGrant(Principal caller, TenantId tenant, PipelineGrantRequest request, Instant now) {
        return http.post()
                .uri("/api/v1/pipeline-grants")
                .contentType(MediaType.APPLICATION_JSON)
                .header(TENANT_HEADER, tenant.value().toString())
                .header(USER_HEADER, caller.id())
                .body(request)
                .retrieve()
                .body(PipelineGrant.class);
    }

    @Override
    public void revokeGrant(Principal caller, TenantId tenant, UUID grantId, Instant now) {
        http.post()
                .uri("/api/v1/pipeline-grants/" + grantId + "/revoke")
                .header(TENANT_HEADER, tenant.value().toString())
                .header(USER_HEADER, caller.id())
                .retrieve()
                .toBodilessEntity();
    }

    /** The serialized size of a template's stages. */
    public record TemplateSize(int bytes) {}

    @Override
    public String toString() {
        return "RemotePipelineClient[" + baseUrl + "]";
    }
}
