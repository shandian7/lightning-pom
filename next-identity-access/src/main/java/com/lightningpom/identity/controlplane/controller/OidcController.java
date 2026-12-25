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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.controlplane.application.OidcSignInService;
import com.lightningpom.identity.controlplane.oidc.OidcFlow;
import com.lightningpom.identity.controlplane.oidc.OidcProtocolException;
import com.lightningpom.identity.controlplane.oidc.OidcSettings;
import com.lightningpom.identity.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.identity.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.identity.core.identity.OidcLoginRejectedException;
import com.lightningpom.platform.controlplane.logging.LogLabels;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The browser-facing half of OIDC: whether the button exists, the redirect to the issuer, and the callback.
 *
 * <p>The callback is a GET and creates a session, which is safe because the state it checks is one this browser
 * stored before it left for the issuer. Failures answer one fixed redirect with no reason in the URL: whether the
 * account is absent, disabled, already bound elsewhere or the token was bad is a distinction for the server log,
 * not for whoever typed the address.
 *
 * <p><b>Two flows share this callback: signing in, and binding an external identity to the account already signed
 * in.</b> The pending flow is one per browser, so starting either replaces the other; the bind marker is cleared by
 * a sign-in start and set by a bind start, which is what keeps a callback from being read as the wrong flow. A bind
 * callback writes the subject to the account this browser is signed in as - never to an account a claim names -
 * which is the whole point of the route: the local account is proved first, the issuer second.
 *
 * <p>The protocol sequence itself - redeem, verify, resolve, bind - belongs to {@link OidcSignInService}; this
 * class keeps the browser's half of it: the flow it stored before leaving, the failure redirect it answers, the
 * session it establishes and the one log line an operator can read afterwards.
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class OidcController {

    private static final Logger log = LoggerFactory.getLogger(OidcController.class);

    private static final String FAILURE = "/?oidc=failed";

    /** The account this browser is binding, present only for a flow started by {@link #bind}. */
    public static final String BIND_ATTRIBUTE = "lightningpom.oidc.bind.account";

    private final OidcSettings settings;
    private final OidcSignInService signIn;
    private final OperatorSessionEstablisher establisher;
    private final Clock clock;

    public OidcController(
            OidcSettings settings, OidcSignInService signIn, OperatorSessionEstablisher establisher, Clock clock) {
        this.settings = settings;
        this.signIn = signIn;
        this.establisher = establisher;
        this.clock = clock;
    }

    /** What the sign-in screen needs before it decides to draw the second button. */
    @GetMapping("/oidc/status")
    public StatusView status() {
        return new StatusView(settings.enabled(), settings.displayName());
    }

    /**
     * Starts a sign-in and hands the browser to the issuer. The pending values live in this browser's session; a
     * second click replaces them rather than accumulating flows.
     */
    @GetMapping("/oidc/authorize")
    public void authorize(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "OIDC is not configured on this deployment");
        }
        try {
            OidcFlow.Pending pending = signIn.begin();
            HttpSession session = request.getSession(true);
            session.setAttribute(OidcFlow.ATTRIBUTE, pending);
            // A sign-in start displaces any bind flow this browser had: both flows share one pending slot, and a
            // stale marker would make the next callback bind an identity nobody asked to bind here.
            session.removeAttribute(BIND_ATTRIBUTE);
            response.sendRedirect(signIn.authorizationUrl(pending));
        } catch (OidcProtocolException unreachable) {
            log.warn("OIDC authorize failed: {}", unreachable.getMessage());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "the OIDC provider is not reachable", unreachable);
        }
    }

    /**
     * Starts binding an external identity to the signed-in account and returns the issuer URL to navigate to.
     *
     * <p>POST rather than GET for the same reason as every other state-changing route: the browser must present the
     * CSRF token, so a page cannot make a signed-in person start a bind flow. The session that will own the binding
     * is the one making this request; the callback never consults a claim to decide whose account is written.
     */
    @PostMapping("/me/oidc-bind")
    public BindStart bind(@AuthenticationPrincipal Principal caller, HttpServletRequest request) {
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "OIDC is not configured on this deployment");
        }
        if (caller == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "binding requires a signed-in session");
        }
        try {
            OidcFlow.Pending pending = signIn.begin();
            HttpSession session = request.getSession(true);
            session.setAttribute(OidcFlow.ATTRIBUTE, pending);
            session.setAttribute(BIND_ATTRIBUTE, caller.id());
            return new BindStart(signIn.authorizationUrl(pending));
        } catch (OidcProtocolException unreachable) {
            log.warn("OIDC bind start failed: {}", unreachable.getMessage());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "the OIDC provider is not reachable", unreachable);
        }
    }

    /**
     * Completes the sign-in. The state is taken out of the session before it is checked, so a replay has nothing
     * to match even if the issuer would still redeem the code.
     */
    @GetMapping("/oidc/callback")
    public void callback(
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "error", required = false) String error,
            @AuthenticationPrincipal Principal caller,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        if (!settings.enabled()) {
            response.sendRedirect(FAILURE);
            return;
        }

        HttpSession session = request.getSession(false);
        Object stored = session == null ? null : session.getAttribute(OidcFlow.ATTRIBUTE);
        Object bindTarget = session == null ? null : session.getAttribute(BIND_ATTRIBUTE);
        if (session != null) {
            session.removeAttribute(OidcFlow.ATTRIBUTE);
            session.removeAttribute(BIND_ATTRIBUTE);
        }
        if (error != null || code == null || !(stored instanceof OidcFlow.Pending pending)) {
            log.warn("OIDC callback refused: no pending flow, or the issuer answered '{}'", LogLabels.safe(error));
            response.sendRedirect(FAILURE);
            return;
        }
        if (pending.expired(clock.instant()) || !OidcFlow.matches(pending.state(), state)) {
            log.warn("OIDC callback refused: the state was expired or did not match this session");
            response.sendRedirect(FAILURE);
            return;
        }

        if (bindTarget != null) {
            completeBind(bindTarget, caller, code, pending, response);
            return;
        }

        completeSignIn(code, pending, request, response);
    }

    /** The sign-in half: the service proves the issuer's answer, and the session is opened here. */
    private void completeSignIn(
            String code, OidcFlow.Pending pending, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        try {
            OidcSignInService.SignIn completed = signIn.complete(code, pending);
            Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                    completed.principal(),
                    null,
                    OperatorAuthenticationProvider.authorities(
                            completed.principal().roles()));
            establisher.establish(
                    authenticated, request.getRemoteAddr(), "oidc", completed.mfaPending(), request, response);
            log.info(
                    "OIDC sign-in completed for issuer '{}' (new binding: {}, second factor pending: {})",
                    settings.issuer(),
                    completed.newlyBound(),
                    completed.mfaPending());
            response.sendRedirect(completed.mfaPending() ? "/?oidc=mfa" : "/");
        } catch (OidcProtocolException | OidcLoginRejectedException refused) {
            log.warn("OIDC sign-in refused: {}", refused.getMessage());
            response.sendRedirect(FAILURE);
        } catch (RuntimeException unexpected) {
            log.error("OIDC sign-in failed unexpectedly", unexpected);
            response.sendRedirect(FAILURE);
        }
    }

    /**
     * The bind half of the callback. The account is the one the session already proved; a browser that started a
     * bind flow and then signed in as somebody else - or signed out - writes nothing, because the marker and the
     * live principal no longer name the same person.
     */
    private void completeBind(
            Object bindTarget, Principal caller, String code, OidcFlow.Pending pending, HttpServletResponse response)
            throws IOException {
        if (caller == null || !caller.id().equals(bindTarget)) {
            log.warn("OIDC bind refused: the session that started the flow is no longer signed in as that account");
            response.sendRedirect(FAILURE);
            return;
        }
        try {
            OidcSignInService.BindOutcome completed = signIn.completeBind(caller, code, pending);
            log.info(
                    "OIDC binding completed for issuer '{}' (new binding: {}, subject: {})",
                    settings.issuer(),
                    completed.written(),
                    LogLabels.safe(completed.subject()));
            response.sendRedirect("/?oidc=bound");
        } catch (OidcProtocolException | OidcLoginRejectedException refused) {
            log.warn("OIDC bind refused: {}", refused.getMessage());
            response.sendRedirect(FAILURE);
        } catch (RuntimeException unexpected) {
            log.error("OIDC bind failed unexpectedly", unexpected);
            response.sendRedirect(FAILURE);
        }
    }

    /** The URL the browser navigates to; the flow itself lives in this session, not in the response. */
    public record BindStart(String redirectUrl) {}

    public record StatusView(boolean enabled, String displayName) {}
}
