package com.lightningpom.platform.controlplane.security;

import org.springframework.web.client.RestClient;

/**
 * Builds the {@link RestClient.Builder} a service uses for its outbound {@code /internal/**} calls.
 *
 * <p>The token stamping is one shape rather than six copies: every peer builder in the split had grown the
 * same five lines, and a second header or a different blank-token rule would have been a call that quietly
 * skipped the door. A blank token keeps the standalone/CI posture - no header, no check - which is the same
 * decision the server-side filter makes.
 */
public final class InternalServiceClientBuilders {

    private InternalServiceClientBuilders() {}

    /** A builder carrying the shared service token when one is configured, and no interceptor when it is not. */
    public static RestClient.Builder builderFor(String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(new InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }
}
