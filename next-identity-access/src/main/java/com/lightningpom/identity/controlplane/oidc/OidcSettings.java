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
package com.lightningpom.identity.controlplane.oidc;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * What a deployment has to say before this control plane can act as an OIDC client.
 *
 * <p>Disabled is a first-class state: a fresh install has no issuer, and the console keeps its password form
 * without a second button. Half-configured is not a state with behaviour - an issuer without a client id, or a
 * client without the absolute callback the provider has to be told, is a deployment mistake that is logged and
 * treated as disabled. Nothing is inferred from the request's Host header, because behind a reverse proxy that is
 * how the callback ends up at an address the provider was never told about.
 */
public record OidcSettings(
        String issuer, String clientId, String clientSecret, String redirectUri, String displayName, String scopes) {

    public OidcSettings {
        issuer = trimToNull(issuer);
        clientId = trimToNull(clientId);
        clientSecret = trimToNull(clientSecret);
        redirectUri = trimToNull(redirectUri);
        displayName = displayName == null || displayName.isBlank() ? "SSO" : displayName.trim();
        scopes = scopes == null || scopes.isBlank() ? "openid profile email" : scopes.trim();
        // The discovery document is addressed relative to the issuer identifier; a trailing slash would make the
        // well-known path double-slashed on some providers and is not part of the identifier they publish.
        if (issuer != null) {
            issuer = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        }
    }

    public boolean enabled() {
        return issuer != null && clientId != null && redirectUri != null && validIssuer() && validRedirect();
    }

    /** True when somebody configured one piece and forgot another; the startup warning reads this. */
    public boolean halfConfigured() {
        return !enabled() && (issuer != null || clientId != null || redirectUri != null);
    }

    /** The scope list, with {@code openid} forced first: an OIDC request without it is not an OIDC request. */
    public List<String> scopeList() {
        return Stream.concat(Stream.of("openid"), Arrays.stream(scopes.split("\\s+")))
                .filter(scope -> !scope.isBlank())
                .distinct()
                .toList();
    }

    public URI issuerUri() {
        return URI.create(issuer);
    }

    public URI redirectUriValue() {
        return URI.create(redirectUri);
    }

    private boolean validIssuer() {
        return absoluteHttp(issuer);
    }

    private boolean validRedirect() {
        return absoluteHttp(redirectUri);
    }

    /**
     * HTTPS everywhere except a loopback literal. The exception exists for the test suite's own stub provider; a
     * production configuration that named {@code http://localhost} would be an issuer on the same machine, which
     * is not a deployment this platform can protect anyway.
     */
    static boolean absoluteHttp(String value) {
        try {
            URI uri = new URI(value);
            if (!uri.isAbsolute() || uri.getHost() == null) {
                return false;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if ("https".equals(scheme)) {
                return true;
            }
            return "http".equals(scheme) && isLoopback(uri.getHost());
        } catch (URISyntaxException _) {
            return false;
        }
    }

    static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || "::1".equals(host)
                || "[::1]".equals(host);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** A copy with a different redirect, used by tests that start a server on a random port. */
    public OidcSettings withRedirectUri(String next) {
        return new OidcSettings(issuer, clientId, clientSecret, next, displayName, scopes);
    }

    /** Every value a log or a test may need, without the client secret. */
    public List<String> describe() {
        return List.of(
                "issuer=" + issuer,
                "clientId=" + clientId,
                "redirectUri=" + redirectUri,
                "secret=" + (clientSecret == null ? "none" : "set"),
                "scopes=" + String.join(" ", scopeList()));
    }
}
