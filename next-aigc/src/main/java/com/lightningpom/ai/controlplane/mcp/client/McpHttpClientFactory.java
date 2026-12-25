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
package com.lightningpom.ai.controlplane.mcp.client;

import java.util.Objects;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;

/** Builds the deliberately no-proxy/no-redirect/no-retry Apache client. */
public final class McpHttpClientFactory {

    private McpHttpClientFactory() {}

    public static CloseableHttpClient create(McpClientProperties properties) {
        Objects.requireNonNull(properties);
        McpNetworkGuard guard = new McpNetworkGuard(AddressPolicy.from(properties), properties.maxUrlLength());
        return create(properties, guard, new GuardedDnsResolver(guard));
    }

    public static CloseableHttpClient create(
            McpClientProperties properties, McpNetworkGuard guard, GuardedDnsResolver resolver) {
        // HttpClient 5.6 moved connect/socket/TTL timeouts from RequestConfig to ConnectionConfig: they are
        // properties of the connection, not of a single request. RequestConfig keeps only the request-scoped
        // timeouts (connection-request and response), which McpHttpTransport still sets per call.
        var connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(properties.connectTimeout()))
                        .build())
                .setMaxConnTotal(64)
                .setMaxConnPerRoute(16)
                .build();
        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setConnectionManagerShared(false)
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableContentCompression()
                .setProxySelector(java.net.ProxySelector.of(null))
                .setRetryStrategy(
                        new DefaultHttpRequestRetryStrategy(0, org.apache.hc.core5.util.TimeValue.ZERO_MILLISECONDS))
                .build();
    }
}
