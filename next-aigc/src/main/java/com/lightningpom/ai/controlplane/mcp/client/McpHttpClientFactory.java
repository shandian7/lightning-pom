package com.lightningpom.ai.controlplane.mcp.client;

import java.util.Objects;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;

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
        var connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(resolver)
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
