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
package com.lightningpom.asset.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.system.UpgradeJobStore;
import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The upgrade job ledger, reached over system-config's internal door. */
public final class RemoteUpgradeJobStore implements UpgradeJobStore {

    private final RestClient http;

    public RemoteUpgradeJobStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public UpgradeJobStore.UpgradeJob find(UUID id) {
        return RemoteCall.call(
                "system-config",
                "UpgradeJobStore.find",
                () -> http.post()
                        .uri("/internal/upgrade-job-store/find")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new FindRequest(id))
                        .retrieve()
                        .body(UpgradeJobStore.UpgradeJob.class));
    }

    @Override
    public List<UpgradeJobStore.UpgradeJob> list(String target, String tenantId, int limit) {
        List<UpgradeJobStore.UpgradeJob> answer = RemoteCall.call(
                "system-config",
                "UpgradeJobStore.list",
                () -> http.post()
                        .uri("/internal/upgrade-job-store/list")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ListRequest(target, tenantId, limit))
                        .retrieve()
                        .body(new ParameterizedTypeReference<List<UpgradeJobStore.UpgradeJob>>() {}));
        return answer == null ? List.of() : answer;
    }

    @Override
    public void record(UpgradeJobStore.UpgradeJob job) {
        RemoteCall.call(
                "system-config",
                "UpgradeJobStore.record",
                () -> http.post()
                        .uri("/internal/upgrade-job-store/record")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(job)
                        .retrieve()
                        .toBodilessEntity());
    }

    public record FindRequest(UUID id) {}

    public record ListRequest(String target, String tenantId, int limit) {}
}
