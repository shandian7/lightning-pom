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

import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.controlplane.oidc.OidcFlow;
import com.lightningpom.identity.controlplane.oidc.OidcProviderClient;
import com.lightningpom.identity.controlplane.oidc.OidcSettings;
import com.lightningpom.identity.controlplane.oidc.OidcTokenVerifier;
import com.lightningpom.identity.core.identity.OidcIdentity;
import com.lightningpom.identity.core.identity.ResolveOidcLoginUseCase;
import com.lightningpom.identity.core.usecase.BindOidcIdentityUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import java.time.Clock;
import org.springframework.stereotype.Component;

/**
 * The application boundary for the OIDC client's two completions: signing in, and binding an identity to the
 * account already signed in.
 *
 * <p>The protocol sequence - redeem the code, verify the ID token, resolve the account, read whether a second
 * factor still owes work - is one operation with one failure vocabulary, and it used to live in the controller
 * beside the session and redirect handling. The two are different jobs: the sequence decides whether this issuer
 * proved a person, and the controller decides what this browser is told and what its session holds. Keeping them
 * apart is also what lets the bind half reuse the same redeem-and-verify steps instead of a second copy.
 *
 * <p>What deliberately stays at the boundary: the session attributes ({@link OidcFlow#ATTRIBUTE} and the bind
 * marker), the empty-session state check, the redirect targets and the log lines. A flow that belongs to a
 * browser is a fact about a request, and an application service that owned a {@code HttpSession} would be the
 * web layer wearing a different package name.
 *
 * <p>Failures travel out unchanged: an unreachable issuer or a refused token is still an
 * {@code OidcProtocolException}/{@code OidcLoginRejectedException}, and the callback still answers one fixed
 * failure redirect for both.
 */
@Component
public final class OidcSignInService {

    private final OidcSettings settings;
    private final OidcProviderClient provider;
    private final OidcTokenVerifier verifier;
    private final ResolveOidcLoginUseCase resolve;
    private final BindOidcIdentityUseCase bindings;
    private final MfaStatusUseCase mfaStatus;
    private final Clock clock;

    public OidcSignInService(
            OidcSettings settings,
            OidcProviderClient provider,
            OidcTokenVerifier verifier,
            ResolveOidcLoginUseCase resolve,
            BindOidcIdentityUseCase bindings,
            MfaStatusUseCase mfaStatus,
            Clock clock) {
        this.settings = settings;
        this.provider = provider;
        this.verifier = verifier;
        this.resolve = resolve;
        this.bindings = bindings;
        this.mfaStatus = mfaStatus;
        this.clock = clock;
    }

    /**
     * Mints one pending flow for the browser that is starting either sign-in or bind.
     *
     * <p>No network: the URL is built separately so a caller that needs the pending values in its session before
     * the issuer is asked keeps that order - an unreachable provider then answers 503 while the browser still
     * holds (and may replace) the flow it started.
     */
    public OidcFlow.Pending begin() {
        return OidcFlow.start(clock.instant());
    }

    /**
     * The issuer URL for a pending flow. Discovery is read here, on the first use, not at startup; an issuer that
     * cannot be reached is an {@code OidcProtocolException} the route maps to 503.
     */
    public String authorizationUrl(OidcFlow.Pending pending) {
        return OidcFlow.authorizationUrl(provider.metadata(), settings, pending);
    }

    /**
     * Redeems and verifies a sign-in callback, then answers the local account it names and whether a second
     * factor is still owed.
     *
     * <p>The two {@code Instant.now()} reads are kept separate the way the callback had them: the token's own
     * window is judged against the clock at verification, and the resolution's audit row is stamped when it is
     * written.
     */
    public SignIn complete(String code, OidcFlow.Pending pending) {
        String idToken = provider.exchangeCode(code, pending.codeVerifier());
        OidcIdentity identity = verifier.verify(idToken, pending.nonce(), clock.instant());
        ResolveOidcLoginUseCase.Result resolved = resolve.resolve(identity, clock.instant());
        // The callback used to make the pending-second-factor decision exactly here, from the resolved principal:
        // an enrolled account gets a confined session and the code card, not a working one.
        boolean mfaPending = mfaStatus.status(resolved.principal()).enrolled();
        return new SignIn(resolved.principal(), resolved.newlyBound(), mfaPending);
    }

    /**
     * Redeems and verifies a bind callback and writes the identity to the caller's own account.
     *
     * @return whether this call wrote the row; {@code false} is the retry case, not an error
     */
    public BindOutcome completeBind(Principal caller, String code, OidcFlow.Pending pending) {
        String idToken = provider.exchangeCode(code, pending.codeVerifier());
        OidcIdentity identity = verifier.verify(idToken, pending.nonce(), clock.instant());
        boolean written = bindings.bind(caller, identity, clock.instant());
        return new BindOutcome(written, identity.subject());
    }

    /**
     * One sign-in the local account has been matched to. The authentication and session are the controller's -
     * this says who, and what is still owed.
     */
    public record SignIn(Principal principal, boolean newlyBound, boolean mfaPending) {}

    /**
     * One explicit binding: whether the row was new, and the subject the completion log reports. The subject
     * never leaves the server as a response value; it is here because the chain row and the log line are the
     * only places that name which external identity was written.
     */
    public record BindOutcome(boolean written, String subject) {}
}
