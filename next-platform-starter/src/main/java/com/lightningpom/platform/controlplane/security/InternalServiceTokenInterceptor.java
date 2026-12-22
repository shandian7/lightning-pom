package com.lightningpom.platform.controlplane.security;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Stamps the deployment's shared service token onto every outbound peer call.
 *
 * <p>The matching server half is {@link InternalServiceTokenFilter}: an internal route refuses a caller that
 * cannot present the token. Attaching it to the peer-only {@code RestClient.Builder} means no client has to
 * remember the header, and - because that builder is never used for a public provider or model call - the
 * token cannot leak to an external host. An unset or blank token adds no header, which is exactly the
 * standalone posture where the server half is also off.
 */
public final class InternalServiceTokenInterceptor implements ClientHttpRequestInterceptor {

    private final String token;

    public InternalServiceTokenInterceptor(String token) {
        this.token = token == null || token.isBlank() ? null : token;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        if (token != null) {
            request.getHeaders().set(InternalServiceTokenFilter.HEADER, token);
        }
        return execution.execute(request, body);
    }
}
