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

import com.lightningpom.core.observation.MetricRetention;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The metric retention windows, read from the service that owns the settings.
 *
 * <p>A cleanup pass cannot act on a table it does not own: it asks, so the window it enforces is the one an operator
 * set rather than a second copy that drifts the first time the schema changes.
 */
@Component
public final class RemoteSystemSettingsService implements SystemSettingsService {

    private static final String SERVICE = "system-config";

    private final RestClient http;

    public RemoteSystemSettingsService(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://127.0.0.1:18087}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public MetricRetention retention() {
        RetentionView answer = http.post()
                .uri("/internal/system-settings/retention")
                .contentType(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(RetentionView.class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered a retention read with nothing");
        }
        return new MetricRetention(Duration.ofMillis(answer.rawMillis()), Duration.ofMillis(answer.rollupMillis()));
    }

    public record RetentionView(long rawMillis, long rollupMillis) {}
}
