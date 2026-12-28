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
package com.lightningpom.identity.tck.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.json.JsonMapper;

/**
 * A tiny OIDC issuer for the tests: discovery, JWKS and a token endpoint that returns a token the test minted.
 *
 * <p>It is deliberately a real HTTP server rather than a mock of the client, because the parts worth testing are
 * the ones that only happen over the wire: the discovery document is parsed, the JWKS is read and cached, the token
 * request carries the PKCE verifier, and a rotated key is fetched once before the token is accepted.
 *
 * <p>It lives in this bundle's main jar (the home the shared test fakes already use, next to
 * {@link DirectUnitOfWork}) because two bundles need it: the adapter tests that drive the OIDC client, and the
 * control plane's API tests that boot a real issuer. Its members are public rather than package-private for the
 * same reason - the two callers are no longer one package.
 */
public final class OidcTestProvider implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final HttpServer server;
    private final String issuer;
    private final KeyPair first;
    private final KeyPair second;
    private final AtomicInteger discoveryHits = new AtomicInteger();
    private final AtomicInteger jwksHits = new AtomicInteger();
    private final AtomicInteger tokenHits = new AtomicInteger();
    private volatile boolean serveSecondKey;
    private volatile String nextToken = "";
    private volatile String lastForm = "";
    private volatile String lastAuthorization = "";

    private OidcTestProvider(HttpServer server, String issuer, KeyPair first, KeyPair second) {
        this.server = server;
        this.issuer = issuer;
        this.first = first;
        this.second = second;
    }

    public static OidcTestProvider start() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            String issuer = "http://127.0.0.1:" + server.getAddress().getPort();
            OidcTestProvider provider =
                    new OidcTestProvider(server, issuer, generator.generateKeyPair(), generator.generateKeyPair());
            server.createContext("/.well-known/openid-configuration", provider::discovery);
            server.createContext("/jwks", provider::jwks);
            server.createContext("/token", provider::token);
            server.start();
            return provider;
        } catch (GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("cannot start the test OIDC provider", failed);
        }
    }

    public String issuer() {
        return issuer;
    }

    public String idToken(
            String nonce,
            String subject,
            String preferredUsername,
            String email,
            boolean emailVerified,
            String audience) {
        return mint(
                first,
                "kid-1",
                issuer,
                audience,
                nonce,
                subject,
                preferredUsername,
                email,
                emailVerified,
                Instant.now().minusSeconds(1),
                Instant.now().plusSeconds(300));
    }

    public String idTokenSignedWithSecondKey(String nonce, String subject, String audience) {
        return mint(
                second,
                "kid-2",
                issuer,
                audience,
                nonce,
                subject,
                "alice",
                null,
                false,
                Instant.now().minusSeconds(1),
                Instant.now().plusSeconds(300));
    }

    public String tokenWithHeader(String header, String payload) {
        return ENCODER.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                + ENCODER.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".";
    }

    public String tokenSignedWithWrongKey(String nonce, String subject, String audience) {
        return mint(
                second,
                "kid-1",
                issuer,
                audience,
                nonce,
                subject,
                "alice",
                null,
                false,
                Instant.now().minusSeconds(1),
                Instant.now().plusSeconds(300));
    }

    public String tokenWithClaimOverrides(
            String nonce, String subject, String audience, String issuerOverride, String claim, Object value) {
        Map<String, Object> claims = claims(
                issuerOverride,
                audience,
                nonce,
                subject,
                "alice",
                null,
                false,
                Instant.now().minusSeconds(1),
                Instant.now().plusSeconds(300));
        claims.put(claim, value);
        return sign(first, "kid-1", claims);
    }

    public String mintWithTimes(String nonce, String subject, String audience, Instant issued, Instant expires) {
        return mint(first, "kid-1", issuer, audience, nonce, subject, "alice", null, false, issued, expires);
    }

    public void nextToken(String token) {
        this.nextToken = token;
    }

    public void rotateToSecondKey() {
        this.serveSecondKey = true;
    }

    public String lastForm() {
        return lastForm;
    }

    public String lastAuthorization() {
        return lastAuthorization;
    }

    public int discoveryHits() {
        return discoveryHits.get();
    }

    public int jwksHits() {
        return jwksHits.get();
    }

    public int tokenHits() {
        return tokenHits.get();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void discovery(HttpExchange exchange) throws IOException {
        discoveryHits.incrementAndGet();
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("issuer", issuer);
        document.put("authorization_endpoint", issuer + "/authorize");
        document.put("token_endpoint", issuer + "/token");
        document.put("jwks_uri", issuer + "/jwks");
        document.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post"));
        respond(exchange, JSON.writeValueAsString(document));
    }

    private void jwks(HttpExchange exchange) throws IOException {
        jwksHits.incrementAndGet();
        KeyPair key = serveSecondKey ? second : first;
        String kid = serveSecondKey ? "kid-2" : "kid-1";
        RSAPublicKey publicKey = (RSAPublicKey) key.getPublic();
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "RSA");
        jwk.put("kid", kid);
        jwk.put("use", "sig");
        jwk.put("alg", "RS256");
        jwk.put("n", ENCODER.encodeToString(unsigned(publicKey.getModulus().toByteArray())));
        jwk.put(
                "e",
                ENCODER.encodeToString(unsigned(publicKey.getPublicExponent().toByteArray())));
        respond(exchange, JSON.writeValueAsString(Map.of("keys", List.of(jwk))));
    }

    private void token(HttpExchange exchange) throws IOException {
        tokenHits.incrementAndGet();
        lastForm = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (lastForm.contains("code=bad-code")) {
            respond(exchange, "{\"error\":\"invalid_grant\"}");
            return;
        }
        respond(exchange, JSON.writeValueAsString(Map.of("id_token", nextToken)));
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String mint(
            KeyPair key,
            String kid,
            String issuer,
            String audience,
            String nonce,
            String subject,
            String preferredUsername,
            String email,
            boolean emailVerified,
            Instant issued,
            Instant expires) {
        Map<String, Object> claims =
                claims(issuer, audience, nonce, subject, preferredUsername, email, emailVerified, issued, expires);
        return sign(key, kid, claims);
    }

    private static Map<String, Object> claims(
            String issuer,
            String audience,
            String nonce,
            String subject,
            String preferredUsername,
            String email,
            boolean emailVerified,
            Instant issued,
            Instant expires) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("aud", audience);
        claims.put("sub", subject);
        claims.put("nonce", nonce);
        claims.put("iat", issued.getEpochSecond());
        claims.put("exp", expires.getEpochSecond());
        if (preferredUsername != null) {
            claims.put("preferred_username", preferredUsername);
        }
        if (email != null) {
            claims.put("email", email);
            claims.put("email_verified", emailVerified);
        }
        return claims;
    }

    private static String sign(KeyPair key, String kid, Map<String, Object> claims) {
        try {
            String header = JSON.writeValueAsString(Map.of("alg", "RS256", "typ", "JWT", "kid", kid));
            String payload = JSON.writeValueAsString(claims);
            String signed = ENCODER.encodeToString(header.getBytes(StandardCharsets.UTF_8)) + "."
                    + ENCODER.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign((RSAPrivateKey) key.getPrivate());
            signer.update(signed.getBytes(StandardCharsets.US_ASCII));
            return signed + "." + ENCODER.encodeToString(signer.sign());
        } catch (GeneralSecurityException | RuntimeException failed) {
            throw new IllegalStateException("cannot mint a test ID Token", failed);
        }
    }

    private static byte[] unsigned(byte[] value) {
        if (value.length > 1 && value[0] == 0) {
            return Arrays.copyOfRange(value, 1, value.length);
        }
        return value;
    }
}
