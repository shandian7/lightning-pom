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
package com.lightningpom.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The tenant's variables with secrets opened, reached over system-config's internal door. */
public final class RemoteTenantVariableResolver implements TenantVariableResolver {

    private final RestClient http;

    public RemoteTenantVariableResolver(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, String> values(TenantId tenant) {
        Map<String, String> answer = RemoteCall.call(
                "system-config",
                "TenantVariableResolver.values",
                () -> http.post()
                        .uri("/internal/tenant-variable/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new TenantRef(tenant.toString()))
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, String>>() {}));
        return answer == null ? Map.of() : answer;
    }

    public record TenantRef(String tenant) {}
}
