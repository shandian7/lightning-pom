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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.platform.controlplane.logging.LogLabels;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * The one place a proved sign-in becomes a live operator session.
 *
 * <p>Password login and the OIDC callback prove different things, but both end with the same session mechanics:
 * rotate the servlet session id, mint the registry token, save the security context, write the login row and its
 * chain event. Keeping those five steps here is what stops the two routes from disagreeing about what "signed in"
 * means. Rotation goes through {@code request.changeSessionId()}, which the cluster delivery's Spring Session
 * store implements as a re-key of the shared row, so session-fixation defence is the same in both deliveries.
 *
 * <p>The registry's previous-token removal is deliberately before the id rotation: the same browser often signs in
 * again on a session the CSRF endpoint already created, and the old row would otherwise stay in the online list
 * until the stale collector reached it.
 */
public final class OperatorSessionEstablisher {

    private final SecurityContextRepository contextRepository;
    private final RecordOperatorLoginUseCase recordLogin;
    private final Clock clock;

    public OperatorSessionEstablisher(
            SecurityContextRepository contextRepository, RecordOperatorLoginUseCase recordLogin, Clock clock) {
        this.contextRepository = contextRepository;
        this.recordLogin = recordLogin;
        this.clock = clock;
    }

    public void establish(
            Authentication authenticated,
            String sourceAddress,
            String via,
            boolean mfaPending,
            HttpServletRequest request,
            HttpServletResponse response) {
        HttpSession session = request.getSession();
        Object previous = session.getAttribute(SessionTokens.ATTRIBUTE);
        String previousDigest =
                previous instanceof String token && !token.isBlank() ? SessionTokens.digestOf(token) : null;
        request.changeSessionId();
        HttpSession current = request.getSession();
        String token = SessionTokens.mint();
        current.setAttribute(SessionTokens.ATTRIBUTE, token);
        // The pending-MFA marker is a property of this sign-in, not of the browser. changeSessionId keeps
        // attributes, so a session that once started an OIDC sign-in and stopped at the code card used to carry the
        // marker into a later, complete password sign-in - which then stayed confined to the verify routes. Every
        // establishment states the answer instead of leaving whatever was there.
        if (mfaPending) {
            current.setAttribute(OidcMfaGuard.PENDING_ATTRIBUTE, Boolean.TRUE);
        } else {
            current.removeAttribute(OidcMfaGuard.PENDING_ATTRIBUTE);
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        contextRepository.saveContext(context, request, response);

        Object principal = authenticated.getPrincipal();
        if (!(principal instanceof Principal caller)) {
            throw new IllegalStateException("authentication has no operator principal");
        }
        String digest = SessionTokens.digestOf(token);
        if (via == null) {
            // The password route keeps its historical chain row; only the external transport adds the two extra
            // facts, so nothing an existing reader filters on changes shape.
            recordLogin.record(caller, LogLabels.safe(sourceAddress), previousDigest, digest, clock.instant());
        } else {
            recordLogin.record(
                    caller,
                    LogLabels.safe(sourceAddress),
                    previousDigest,
                    digest,
                    clock.instant(),
                    via,
                    mfaPending ? "pending" : "none");
        }
    }
}
