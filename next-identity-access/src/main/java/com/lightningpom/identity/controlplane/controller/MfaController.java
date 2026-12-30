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

import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.usecase.BeginMfaEnrollmentUseCase;
import com.lightningpom.core.usecase.ConfirmMfaEnrollmentUseCase;
import com.lightningpom.identity.controlplane.security.MfaCodeAttemptGuard;
import com.lightningpom.identity.core.identity.MfaNotPendingException;
import com.lightningpom.identity.core.identity.MfaStatus;
import com.lightningpom.identity.core.identity.MfaUnavailableException;
import com.lightningpom.identity.core.usecase.DisableMfaUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import com.lightningpom.identity.core.usecase.VerifyMfaLoginUseCase;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Instant;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's own second factor: what state it is in, beginning an enrollment, confirming it, and removing it.
 *
 * <p>Every route is self-scoped. None takes an account id, because a route that did would be a second way to
 * change somebody else's factor - and the one administrative route that exists for that lives on the user
 * controller with its own OWNER-only action.
 *
 * <p>The enrollment response carries the secret and the {@code otpauth://} URI. It is returned once, from the
 * route that generates it; no read exposes it again, and the stored form is sealed.
 */
@RestController
@RequestMapping(path = "/api/v1/session/mfa", produces = MediaType.APPLICATION_JSON_VALUE)
public class MfaController {

    private final MfaStatusUseCase status;
    private final BeginMfaEnrollmentUseCase begin;
    private final ConfirmMfaEnrollmentUseCase confirm;
    private final DisableMfaUseCase disable;
    private final VerifyMfaLoginUseCase verifyLogin;
    private final MfaCodeAttemptGuard attempts;
    private final Clock clock;

    public MfaController(
            MfaStatusUseCase status,
            BeginMfaEnrollmentUseCase begin,
            ConfirmMfaEnrollmentUseCase confirm,
            DisableMfaUseCase disable,
            VerifyMfaLoginUseCase verifyLogin,
            MfaCodeAttemptGuard attempts,
            Clock clock) {
        this.status = status;
        this.begin = begin;
        this.confirm = confirm;
        this.disable = disable;
        this.verifyLogin = verifyLogin;
        this.attempts = attempts;
        this.clock = clock;
    }

    @GetMapping
    public MfaStatusView own(@AuthenticationPrincipal Principal caller) {
        MfaStatus current = status.status(caller);
        return new MfaStatusView(current.enrolled(), current.pending(), current.required());
    }

    @PostMapping("/enroll")
    public MfaEnrollmentView enroll(@AuthenticationPrincipal Principal caller) {
        BeginMfaEnrollmentUseCase.Enrollment enrollment = begin.begin(caller, clock.instant());
        return new MfaEnrollmentView(enrollment.secret(), enrollment.otpauthUri());
    }

    /**
     * 204 and nothing back: the fact that a code was accepted is the whole answer. The browser that made the
     * change keeps its session; every other browser of this account is ended by the use case.
     */
    @PostMapping("/activate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void activate(
            @AuthenticationPrincipal Principal caller,
            @RequestBody Code body,
            HttpSession session,
            HttpServletRequest request) {
        withCodeAttempt(caller, request, () -> confirm.confirm(caller, body.code(), digest(session), clock.instant()));
    }

    @PostMapping("/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(
            @AuthenticationPrincipal Principal caller,
            @RequestBody Code body,
            HttpSession session,
            HttpServletRequest request) {
        withCodeAttempt(caller, request, () -> disable.disable(caller, body.code(), digest(session), clock.instant()));
    }

    /**
     * The second half of an OIDC sign-in. The session exists but is confined here by {@link OidcMfaGuard}; the code
     * is checked exactly as the password route checks it, including the step-replay rule and the shared throttle.
     */
    @PostMapping("/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verify(
            @AuthenticationPrincipal Principal caller,
            @RequestBody Code body,
            HttpSession session,
            HttpServletRequest request) {
        requirePending(session);
        MfaCodeAttemptGuard.Attempt attempt = attempts.acquire(caller, request);
        verifyWithAttempt(caller, body, attempt, session, clock.instant());
    }

    private static void requirePending(HttpSession session) {
        if (session.getAttribute(OidcMfaGuard.PENDING_ATTRIBUTE) == null) {
            throw new MfaNotPendingException();
        }
    }

    /**
     * Runs the code check under the acquired attempt: a success clears the pending attribute and the throttle,
     * an INVALID or REPLAYED rejection keeps the counted failure, any other failure releases it. The attempt
     * bookkeeping lives here so the keep-or-release decision stays next to the outcome that drives it.
     */
    private void verifyWithAttempt(
            Principal caller, Code body, MfaCodeAttemptGuard.Attempt attempt, HttpSession session, Instant now) {
        boolean keepFailure = false;
        try {
            switch (verifyLogin.verify(caller, body.code(), now)) {
                case OK, NOT_REQUIRED -> {
                    session.removeAttribute(OidcMfaGuard.PENDING_ATTRIBUTE);
                    attempts.clearOnSuccess(attempt);
                }
                case INVALID -> {
                    keepFailure = true;
                    throw new MfaCodeRejectedException(false);
                }
                case REPLAYED -> {
                    keepFailure = true;
                    throw new MfaCodeRejectedException(true);
                }
                case REQUIRED -> throw new MfaCodeRejectedException(false);
            }
        } catch (MfaCodeRejectedException rejected) {
            if (!keepFailure) {
                attempts.release(attempt);
            }
            throw rejected;
        } catch (DataAccessException | MfaUnavailableException failure) {
            attempts.release(attempt);
            Failures.rethrow(failure);
        }
    }

    private void withCodeAttempt(Principal caller, HttpServletRequest request, Runnable proved) {
        MfaCodeAttemptGuard.Attempt attempt = attempts.acquire(caller, request);
        boolean refund = true;
        try {
            proved.run();
            attempts.clearOnSuccess(attempt);
            refund = false;
        } catch (MfaCodeRejectedException rejected) {
            refund = false;
            throw rejected;
        } finally {
            if (refund) {
                attempts.release(attempt);
            }
        }
    }

    private static String digest(HttpSession session) {
        Object token = session.getAttribute(SessionTokens.ATTRIBUTE);
        return token instanceof String value && !value.isBlank() ? SessionTokens.digestOf(value) : null;
    }

    public record MfaStatusView(boolean enrolled, boolean pending, boolean required) {}

    public record MfaEnrollmentView(String secret, String otpauthUri) {}

    public record Code(String code) {

        public Code {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("code is required");
            }
        }
    }
}
