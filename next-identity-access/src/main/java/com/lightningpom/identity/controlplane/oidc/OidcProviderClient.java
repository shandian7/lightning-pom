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

import com.lightningpom.platform.controlplane.http.RetryingHttpClient;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The network half of the OIDC client: discovery, the token endpoint, and the issuer's signing keys.
 *
 * <p>Deliberately small and fail-closed. No redirects are followed (a redirected discovery or token response is
 * not the endpoint the deployment named), every response is bounded, and every failure is an
 * {@link OidcProtocolException} whose message never contains a token, code, verifier or secret.
 *
 * <p>The two caches are per instance and time-bounded; there is no background refresh because this platform has no
 * scheduler. A key id that is not in the cached set triggers one refresh before the token is refused, which is the
 * shape a provider's key rotation needs without a timer.
 */
public final class OidcProviderClient {

    private static final Duration METADATA_TTL = Duration.ofHours(1);
    private static final Duration JWKS_TTL = Duration.ofHours(1);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final int MAX_BODY_BYTES = 1 << 20;

    private final OidcSettings settings;
    private final HttpClient http;
    private final RetryingHttpClient retrying;
    private final JsonMapper json = JsonMapper.builder().build();
    private volatile CachedMetadata metadata;
    private volatile CachedJwks jwks;

    public OidcProviderClient(OidcSettings settings) {
        this.settings = settings;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.retrying = new RetryingHttpClient(this.http);
    }

    public OidcProviderMetadata metadata() {
        CachedMetadata cached = metadata;
        if (cached != null && cached.fetchedAt().plus(METADATA_TTL).isAfter(Instant.now())) {
            return cached.value();
        }
        synchronized (this) {
            cached = metadata;
            if (cached != null && cached.fetchedAt().plus(METADATA_TTL).isAfter(Instant.now())) {
                return cached.value();
            }
            OidcProviderMetadata fetched = fetchMetadata();
            metadata = new CachedMetadata(fetched, Instant.now());
            return fetched;
        }
    }

    /**
     * The signing keys, cached for an hour. {@code refresh} forces a fetch once, which is what an unknown
     * {@code kid} pays for before the token is refused.
     */
    public List<SigningKey> signingKeys(boolean refresh) {
        CachedJwks cached = jwks;
        if (!refresh && cached != null && cached.fetchedAt().plus(JWKS_TTL).isAfter(Instant.now())) {
            return cached.keys();
        }
        synchronized (this) {
            cached = jwks;
            if (!refresh && cached != null && cached.fetchedAt().plus(JWKS_TTL).isAfter(Instant.now())) {
                return cached.keys();
            }
            List<SigningKey> fetched = fetchSigningKeys(metadata().jwksUri());
            jwks = new CachedJwks(fetched, Instant.now());
            return fetched;
        }
    }

    /**
     * Redeems an authorization code and returns the raw ID Token. The access token is deliberately not returned:
     * this delivery does not call UserInfo and does not use the token for anything, so keeping it would only widen
     * what a log or a heap dump could contain.
     */
    public String exchangeCode(String code, String codeVerifier) {
        OidcProviderMetadata metadata = metadata();
        String clientId = settings.clientId();
        String clientSecret = settings.clientSecret();
        Set<String> methods = metadata.tokenEndpointAuthMethods();

        List<String[]> form = new ArrayList<>();
        form.add(new String[] {"grant_type", "authorization_code"});
        form.add(new String[] {"code", code});
        form.add(new String[] {"redirect_uri", settings.redirectUri()});
        form.add(new String[] {"client_id", clientId});
        form.add(new String[] {"code_verifier", codeVerifier});

        HttpRequest.Builder request = HttpRequest.newBuilder(metadata.tokenEndpoint())
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded");

        if (clientSecret != null) {
            if (methods.isEmpty() || methods.contains("client_secret_basic")) {
                String pair = encode(clientId) + ":" + encode(clientSecret);
                request.header(
                        "Authorization",
                        "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
            } else if (methods.contains("client_secret_post")) {
                form.add(new String[] {"client_secret", clientSecret});
            } else {
                throw new OidcProtocolException(
                        "the issuer supports none of the client authentication methods this client implements: "
                                + methods);
            }
        }

        request.POST(HttpRequest.BodyPublishers.ofString(formBody(form)));
        byte[] body = send(request.build());
        JsonNode answer;
        try {
            answer = json.readTree(body);
        } catch (JacksonException unreadable) {
            throw new OidcProtocolException("the token endpoint did not answer with JSON", unreadable);
        }
        JsonNode error = answer.get("error");
        if (error != null) {
            String codeValue = error.isString() ? error.asString() : "unknown";
            throw new OidcProtocolException("the token endpoint refused the code: " + codeValue);
        }
        JsonNode idToken = answer.get("id_token");
        if (idToken == null || !idToken.isString() || idToken.asString().isBlank()) {
            throw new OidcProtocolException("the token endpoint answered without an id_token");
        }
        return idToken.asString();
    }

    private OidcProviderMetadata fetchMetadata() {
        URI discovery = URI.create(settings.issuer() + "/.well-known/openid-configuration");
        JsonNode document;
        byte[] body = get(discovery);
        try {
            document = json.readTree(body);
        } catch (JacksonException unreadable) {
            throw new OidcProtocolException("the discovery document did not parse", unreadable);
        }

        String issuer = text(document, "issuer");
        if (!settings.issuer().equals(issuer)) {
            throw new OidcProtocolException(
                    "the discovery document names issuer '" + issuer + "', not the configured one");
        }
        URI authorization = uri(document, "authorization_endpoint");
        URI token = uri(document, "token_endpoint");
        URI keys = uri(document, "jwks_uri");
        Set<String> methods = new LinkedHashSet<>();
        JsonNode named = document.get("token_endpoint_auth_methods_supported");
        if (named != null && named.isArray()) {
            for (JsonNode method : named) {
                if (method.isString()) {
                    methods.add(method.asString());
                }
            }
        }
        return new OidcProviderMetadata(issuer, authorization, token, keys, methods);
    }

    private List<SigningKey> fetchSigningKeys(URI jwksUri) {
        JsonNode document;
        byte[] body = get(jwksUri);
        try {
            document = json.readTree(body);
        } catch (JacksonException unreadable) {
            throw new OidcProtocolException("the JWKS document did not parse", unreadable);
        }
        JsonNode keys = document.get("keys");
        if (keys == null || !keys.isArray()) {
            throw new OidcProtocolException("the JWKS document has no keys array");
        }
        List<SigningKey> out = new ArrayList<>();
        for (JsonNode key : keys) {
            signingKey(key).ifPresent(out::add);
        }
        if (out.isEmpty()) {
            throw new OidcProtocolException("the JWKS document holds no usable RS256 signing key");
        }
        return List.copyOf(out);
    }

    private static Optional<SigningKey> signingKey(JsonNode key) {
        if (!"RSA".equals(fieldText(key, "kty"))) {
            return Optional.empty();
        }
        String use = fieldText(key, "use");
        String algorithm = fieldText(key, "alg");
        if ((use != null && !"sig".equals(use)) || (algorithm != null && !"RS256".equals(algorithm))) {
            return Optional.empty();
        }
        String modulus = fieldText(key, "n");
        String exponent = fieldText(key, "e");
        if (modulus == null || exponent == null) {
            return Optional.empty();
        }
        try {
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(
                            new BigInteger(1, Base64.getUrlDecoder().decode(modulus)),
                            new BigInteger(1, Base64.getUrlDecoder().decode(exponent))));
            if (publicKey.getModulus().bitLength() < 2048) {
                return Optional.empty();
            }
            return Optional.of(new SigningKey(fieldText(key, "kid"), publicKey));
        } catch (IllegalArgumentException | GeneralSecurityException bestEffortFailure) {
            // swallow: a malformed key is skipped rather than failing the whole set: one bad entry must not make a
            // provider's rotation a denial of service for every valid key beside it.
            System.getLogger(OidcProviderClient.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            return Optional.empty();
        }
    }

    private static String fieldText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null ? null : value.asString();
    }

    /**
     * One request, with the body read through a ceiling rather than after it. {@code ofByteArray} buffers what the
     * peer sends and the size was checked afterwards, so a provider that never stops writing could exhaust the heap
     * before the check ran. The stream is closed on every path, including the refusal, so the connection is
     * released rather than left half-read.
     */
    /**
     * A metadata or key document is a GET, so a peer that answers with a transient failure gets a second
     * attempt. The token exchange below is not a GET and stays a single try: repeating a code exchange is
     * exactly the kind of "one more attempt" that turns one sign-in into two.
     */
    private byte[] get(URI uri) {
        if (!OidcSettings.absoluteHttp(uri.toString())) {
            throw new OidcProtocolException(
                    "refusing a non-HTTPS OIDC endpoint: " + uri.getScheme() + "://" + uri.getHost());
        }
        try {
            return retrying.get(uri, REQUEST_TIMEOUT, Map.of("Accept", "application/json"), MAX_BODY_BYTES);
        } catch (IOException failed) {
            throw new OidcProtocolException("the OIDC endpoint did not answer", failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OidcProtocolException("the OIDC request was interrupted", interrupted);
        }
    }

    private byte[] send(HttpRequest request) {
        URI uri = request.uri();
        if (!OidcSettings.absoluteHttp(uri.toString())) {
            throw new OidcProtocolException(
                    "refusing a non-HTTPS OIDC endpoint: " + uri.getScheme() + "://" + uri.getHost());
        }
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failed) {
            throw new OidcProtocolException("the OIDC endpoint did not answer", failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OidcProtocolException("the OIDC request was interrupted", interrupted);
        }
        try (InputStream body = response.body()) {
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new OidcProtocolException("the OIDC endpoint answered " + status);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8_192];
            int read;
            while ((read = body.read(buffer)) > 0) {
                if (out.size() + read > MAX_BODY_BYTES) {
                    throw new OidcProtocolException(
                            "the OIDC endpoint answered with more than " + MAX_BODY_BYTES + " bytes");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException failed) {
            throw new OidcProtocolException("the OIDC endpoint's body could not be read", failed);
        }
    }

    private static String formBody(List<String[]> form) {
        return form.stream()
                .map(pair -> encode(pair[0]) + "=" + encode(pair[1]))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode document, String field) {
        JsonNode value = document.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new OidcProtocolException("the discovery document has no " + field);
        }
        return value.asString();
    }

    private static URI uri(JsonNode document, String field) {
        String value = text(document, field);
        if (!OidcSettings.absoluteHttp(value)) {
            throw new OidcProtocolException(
                    field + " is not an absolute HTTPS endpoint: " + value.toLowerCase(Locale.ROOT));
        }
        return URI.create(value);
    }

    /** One usable RSA signing key, with the {@code kid} the token's header may name. */
    public record SigningKey(String kid, RSAPublicKey publicKey) {}

    private record CachedMetadata(OidcProviderMetadata value, Instant fetchedAt) {}

    private record CachedJwks(List<SigningKey> keys, Instant fetchedAt) {}
}
