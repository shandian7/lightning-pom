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
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseInfo;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The release channel, reached over system-config's internal door. */
public final class RemoteReleaseChannel implements ReleaseChannel {

    private final RestClient http;

    public RemoteReleaseChannel(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<ReleaseInfo> latest(String component) {
        ReleaseInfo answer = RemoteCall.call(
                "system-config",
                "ReleaseChannel.latest",
                () -> http.post()
                        .uri("/internal/release-channel/latest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ChannelRequest(component, null))
                        .retrieve()
                        .body(ReleaseInfo.class));
        return Optional.ofNullable(answer);
    }

    @Override
    public Optional<ReleaseInfo> byVersion(String component, String version) {
        ReleaseInfo answer = RemoteCall.call(
                "system-config",
                "ReleaseChannel.byVersion",
                () -> http.post()
                        .uri("/internal/release-channel/by-version")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ChannelRequest(component, version))
                        .retrieve()
                        .body(ReleaseInfo.class));
        return Optional.ofNullable(answer);
    }

    public record ChannelRequest(String component, String version) {}
}
