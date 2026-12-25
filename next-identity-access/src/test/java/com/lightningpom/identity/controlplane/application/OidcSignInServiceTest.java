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
package com.lightningpom.identity.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.controlplane.oidc.OidcFlow;
import com.lightningpom.identity.controlplane.oidc.OidcProtocolException;
import com.lightningpom.identity.controlplane.oidc.OidcProviderClient;
import com.lightningpom.identity.controlplane.oidc.OidcProviderMetadata;
import com.lightningpom.identity.controlplane.oidc.OidcSettings;
import com.lightningpom.identity.controlplane.oidc.OidcTokenVerifier;
import com.lightningpom.identity.core.identity.MfaStatus;
import com.lightningpom.identity.core.identity.OidcIdentity;
import com.lightningpom.identity.core.identity.ResolveOidcLoginUseCase;
import com.lightningpom.identity.core.usecase.BindOidcIdentityUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The protocol half of the OIDC routes: mint the flow, build its URL, and turn the issuer's answer into the local
 * account it names. The browser half - session, redirect, log line - stays in the controller and is covered by the
 * two HTTP suites.
 */
class OidcSignInServiceTest {

    private static final OidcSettings SETTINGS = new OidcSettings(
            "https://issuer.example",
            "client-1",
            "secret",
            "https://issuer.example/callback",
            "Test SSO",
            "openid profile email");

    private static final OidcProviderMetadata METADATA = new OidcProviderMetadata(
            "https://issuer.example",
            URI.create("https://issuer.example/authorize"),
            URI.create("https://issuer.example/token"),
            URI.create("https://issuer.example/jwks"),
            Set.of("client_secret_basic"));

    private static final Principal CALLER = new Principal("account-1", TenantId.STANDALONE, Set.of(Role.OWNER));

    private static final OidcIdentity IDENTITY =
            new OidcIdentity("https://issuer.example", "subject-1", "operator", "operator@example.test", true);

    private final OidcProviderClient provider = mock(OidcProviderClient.class);

    private final OidcTokenVerifier verifier = mock(OidcTokenVerifier.class);

    private final ResolveOidcLoginUseCase resolve = mock(ResolveOidcLoginUseCase.class);

    private final BindOidcIdentityUseCase bindings = mock(BindOidcIdentityUseCase.class);

    private final MfaStatusUseCase mfaStatus = mock(MfaStatusUseCase.class);

    private final OidcSignInService service =
            new OidcSignInService(SETTINGS, provider, verifier, resolve, bindings, mfaStatus, Clock.systemUTC());

    @Test
    void everyStartMintsItsOwnStateNonceAndPkceVerifier() {
        OidcFlow.Pending first = service.begin();
        OidcFlow.Pending second = service.begin();

        assertFalse(first.state().isBlank());
        assertFalse(first.nonce().isBlank());
        assertFalse(first.codeVerifier().isBlank());
        assertNotEquals(first.state(), second.state(), "two starts must not share a state");
        assertNotEquals(first.nonce(), second.nonce(), "two starts must not share a nonce");
        assertNotEquals(first.codeVerifier(), second.codeVerifier(), "two starts must not share the PKCE verifier");
        assertFalse(first.expired(first.createdAt().plusSeconds(60)), "the flow is not expired after a minute");
        assertTrue(first.expired(first.createdAt().plusSeconds(11 * 60)), "the ten-minute ceiling still ends the flow");
    }

    @Test
    void theAuthorizationUrlCarriesThisFlowAndThisClientOnly() {
        when(provider.metadata()).thenReturn(METADATA);
        OidcFlow.Pending pending = service.begin();

        Map<String, String> query = query(service.authorizationUrl(pending));

        assertEquals("code", query.get("response_type"));
        assertEquals("client-1", query.get("client_id"));
        assertEquals("https://issuer.example/callback", query.get("redirect_uri"));
        assertEquals("openid profile email", query.get("scope"));
        assertEquals(pending.state(), query.get("state"));
        assertEquals(pending.nonce(), query.get("nonce"));
        assertEquals("S256", query.get("code_challenge_method"));
        assertFalse(query.get("code_challenge").isBlank(), "PKCE is part of every authorization request");
    }

    @Test
    void anUnreachableIssuerStillFailsAsAProtocolRefusal() {
        when(provider.metadata()).thenThrow(new OidcProtocolException("the OIDC endpoint did not answer"));

        assertThrows(OidcProtocolException.class, () -> service.authorizationUrl(service.begin()));
    }

    @Test
    void aCompletedSignInAnswersTheResolvedAccountAndTheSecondFactorOwed() {
        OidcFlow.Pending pending = service.begin();
        when(provider.exchangeCode("good-code", pending.codeVerifier())).thenReturn("id-token");
        when(verifier.verify(eq("id-token"), eq(pending.nonce()), any(Instant.class)))
                .thenReturn(IDENTITY);
        when(resolve.resolve(eq(IDENTITY), any(Instant.class)))
                .thenReturn(new ResolveOidcLoginUseCase.Result(CALLER, true));
        when(mfaStatus.status(CALLER)).thenReturn(new MfaStatus(true, true, false));

        OidcSignInService.SignIn completed = service.complete("good-code", pending);

        assertEquals(CALLER, completed.principal());
        assertTrue(completed.newlyBound());
        assertTrue(completed.mfaPending(), "an enrolled account owes its second factor after an OIDC sign-in");
        verify(mfaStatus).status(CALLER);
    }

    @Test
    void anAccountWithoutAFactorIsSignedInWithoutTheCodeCard() {
        OidcFlow.Pending pending = service.begin();
        when(provider.exchangeCode("good-code", pending.codeVerifier())).thenReturn("id-token");
        when(verifier.verify(eq("id-token"), eq(pending.nonce()), any(Instant.class)))
                .thenReturn(IDENTITY);
        when(resolve.resolve(eq(IDENTITY), any(Instant.class)))
                .thenReturn(new ResolveOidcLoginUseCase.Result(CALLER, false));
        when(mfaStatus.status(CALLER)).thenReturn(new MfaStatus(false, false, false));

        OidcSignInService.SignIn completed = service.complete("good-code", pending);

        assertFalse(completed.newlyBound());
        assertFalse(completed.mfaPending());
    }

    @Test
    void aRefusedCodeNeverReachesTheVerifier() {
        OidcFlow.Pending pending = service.begin();
        when(provider.exchangeCode("bad-code", pending.codeVerifier()))
                .thenThrow(new OidcProtocolException("the token endpoint refused the code: invalid_grant"));

        assertThrows(OidcProtocolException.class, () -> service.complete("bad-code", pending));
        verify(verifier, never()).verify(any(), any(), any());
        verify(resolve, never()).resolve(any(), any());
    }

    @Test
    void aCompletedBindAnswersWhetherTheRowWasNewAndWhichSubjectItNames() {
        OidcFlow.Pending pending = service.begin();
        when(provider.exchangeCode("good-code", pending.codeVerifier())).thenReturn("id-token");
        when(verifier.verify(eq("id-token"), eq(pending.nonce()), any(Instant.class)))
                .thenReturn(IDENTITY);
        when(bindings.bind(eq(CALLER), eq(IDENTITY), any(Instant.class))).thenReturn(true);

        OidcSignInService.BindOutcome completed = service.completeBind(CALLER, "good-code", pending);

        assertTrue(completed.written());
        assertEquals("subject-1", completed.subject());
        verify(bindings).bind(eq(CALLER), eq(IDENTITY), any(Instant.class));
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            int split = pair.indexOf('=');
            out.put(
                    URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
