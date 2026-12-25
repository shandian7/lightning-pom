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
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.UpgradeStage;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The upgrade job service, reached over HTTP in the service that owns the upgrade centre.
 *
 * <p>The job ledger lives with the service that owns the upgrade channel, so this module folds an agent's
 * progress report into that ledger from here. The caller's identity travels in headers, because the owning
 * service is the one that authorizes the write: a progress report from an account that may not touch this
 * tenant's machines is refused there, not here.
 *
 * <p>A null caller is the observer folding a frame: the session that carried it was already authorized, and
 * inventing a principal here would only be a signature with no meaning. The owner reads that as "no caller to
 * check" and records the job under the platform's own actor.
 */
public final class RemoteUpgradeJobService implements UpgradeJobService {

    /** The service that owns the upgrade job ledger. */
    private static final String SERVICE = "system-config";

    private final RestClient http;
    private final String baseUrl;

    public RemoteUpgradeJobService(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void startAgentJob(
            Principal caller,
            String tenantId,
            String agentId,
            UUID jobId,
            String fromVersion,
            String toVersion,
            String packageName,
            String packageSha256) {
        UpgradeJobRequest request =
                new UpgradeJobRequest(tenantId, agentId, jobId, fromVersion, toVersion, packageName, packageSha256);
        RemoteCall.call(
                SERVICE,
                "UpgradeJobService.startAgentJob",
                () -> http.post()
                        .uri("/internal/upgrade-job-service/start-agent-job")
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers -> RemoteCall.identify(headers, caller))
                        .body(request)
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public void advance(UUID jobId, UpgradeStage stage, int percent, String detail) {
        UpgradeProgressRequest request = new UpgradeProgressRequest(jobId, stage, percent, detail);
        RemoteCall.call(
                SERVICE,
                "UpgradeJobService.advance",
                () -> http.post()
                        .uri("/internal/upgrade-job-service/advance")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(request)
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public String toString() {
        return "RemoteUpgradeJobService[" + baseUrl + "]";
    }
}
