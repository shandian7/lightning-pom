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

import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.MfaAlreadyEnrolledException;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.identity.MfaEnrollmentSupersededException;
import com.lightningpom.core.identity.MfaNotEnrolledException;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.identity.controlplane.oidc.OidcProtocolException;
import com.lightningpom.identity.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.identity.core.identity.InvitationRejectedException;
import com.lightningpom.identity.core.identity.MfaChallengeRequiredException;
import com.lightningpom.identity.core.identity.MfaNotPendingException;
import com.lightningpom.identity.core.identity.MfaUnavailableException;
import com.lightningpom.identity.core.identity.MfaVerifyThrottledException;
import com.lightningpom.identity.core.identity.OidcLoginRejectedException;
import com.lightningpom.identity.core.usecase.ChangePasswordUseCase;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The identity domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class IdentityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(IdentityExceptionHandler.class);

    /**
     * The text is the provider's constant rather than the exception's message on purpose: what a caller
     * may learn from a failed login is fixed by this string, not by whatever a future provider decides
     * to put in an exception.
     */
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ErrorView> badCredentials() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView(OperatorAuthenticationProvider.FAILURE_MESSAGE, "CREDENTIALS"));
    }

    /**
     * 403, not 400: the request was well formed and the caller is who they say they are, they just could not
     * prove the secret they already have. Telling those two failures apart is what makes a locked-out person
     * try their old password instead of inventing a new one over and over.
     */
    @ExceptionHandler(ChangePasswordUseCase.WrongPasswordException.class)
    ResponseEntity<ErrorView> wrongPassword(ChangePasswordUseCase.WrongPasswordException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView(e.getMessage(), "WRONG_PASSWORD"));
    }

    /**
     * The password was right and the account has a confirmed factor, so the login is not refused - it is
     * incomplete. The client reads this code, shows a code field and re-submits the same credentials with it.
     */
    @ExceptionHandler(MfaChallengeRequiredException.class)
    ResponseEntity<ErrorView> mfaRequired(MfaChallengeRequiredException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ErrorView(e.getMessage(), "MFA_REQUIRED"));
    }

    @ExceptionHandler(MfaCodeRejectedException.class)
    ResponseEntity<ErrorView> mfaCodeRejected(MfaCodeRejectedException e) {
        String code = e.replayed() ? "MFA_REPLAYED" : "MFA_INVALID";
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ErrorView(e.getMessage(), code));
    }

    /**
     * 503 because this is the platform's own precondition, not the caller's mistake: an enrolled account cannot
     * be proved without the key that opens its registration, and treating it as unregistered would be a security
     * downgrade dressed as availability.
     */
    @ExceptionHandler(MfaUnavailableException.class)
    ResponseEntity<ErrorView> mfaUnavailable(MfaUnavailableException e) {
        // The detail names the property to set and is exactly what an attacker probing the deployment wants to
        // learn. It belongs in the log, where the operator reads it; the caller gets the same sentence for a
        // missing key, a malformed one and a row sealed by another key.
        log.error("MFA is unavailable: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView(
                        "MFA is not usable on this deployment; the server log names the cause", "MFA_UNAVAILABLE"));
    }

    @ExceptionHandler(MfaAlreadyEnrolledException.class)
    ResponseEntity<ErrorView> mfaAlreadyEnrolled(MfaAlreadyEnrolledException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "MFA_ALREADY_ENROLLED"));
    }

    @ExceptionHandler(MfaEnrollmentSupersededException.class)
    ResponseEntity<ErrorView> mfaEnrollmentSuperseded(MfaEnrollmentSupersededException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "MFA_ENROLLMENT_SUPERSEDED"));
    }

    @ExceptionHandler(MfaNotEnrolledException.class)
    ResponseEntity<ErrorView> mfaNotEnrolled(MfaNotEnrolledException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "MFA_NOT_ENROLLED"));
    }

    @ExceptionHandler(MfaNotPendingException.class)
    ResponseEntity<ErrorView> mfaNotPending(MfaNotPendingException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "MFA_NOT_PENDING"));
    }

    @ExceptionHandler(MfaVerifyThrottledException.class)
    ResponseEntity<ErrorView> mfaVerifyThrottled(MfaVerifyThrottledException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(new ErrorView(e.getMessage(), "MFA_THROTTLED"));
    }

    /**
     * The OIDC callback answers this with a redirect, so the handler is the safety net for any other route that
     * reaches the resolution use case. It says no more than a failed password does: which external identity was
     * refused and why is a server-log fact.
     */
    @ExceptionHandler(OidcLoginRejectedException.class)
    ResponseEntity<ErrorView> oidcLoginRejected(OidcLoginRejectedException e) {
        log.warn("OIDC sign-in refused: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView("sign-in was not accepted", "CREDENTIALS"));
    }

    /**
     * The issuer's own side failed: discovery or token endpoints were unreachable, or an answer was malformed.
     * 503 rather than 500 - the platform is fine, the external dependency is not - and the message carries no
     * token, code or verifier.
     */
    @ExceptionHandler(OidcProtocolException.class)
    ResponseEntity<ErrorView> oidcProtocol(OidcProtocolException e) {
        log.warn("OIDC provider failed: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView("the external sign-in provider is not usable right now", "OIDC_UNAVAILABLE"));
    }

    /**
     * A tenant id that is already registered. Reachable today only if the minted id collides, but the type
     * exists and its javadoc says the collision is "worth naming in the answer" — so naming it is the handler's
     * job, and leaving it out would mean the one refusal this store raises deliberately arrives as a 500.
     */
    @ExceptionHandler(TenantAlreadyExistsException.class)
    public ResponseEntity<ErrorView> tenantExists(TenantAlreadyExistsException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "TENANT_EXISTS"));
    }

    @ExceptionHandler(TenantDisplayNameTakenException.class)
    ResponseEntity<ErrorView> tenantDisplayNameTaken(TenantDisplayNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * A login name another account already answers to. 409, not 500: minting an invitation or creating a member is
     * a conflict the caller can act on, and the contract names this code for a login name exactly as it does for a
     * tenant or machine name.
     */
    @ExceptionHandler(LoginNameAlreadyTakenException.class)
    ResponseEntity<ErrorView> loginNameTaken(LoginNameAlreadyTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /** The registry row is asset-owned; its 409 travels back through {@code AssetClient} as this domain refusal. */
    @ExceptionHandler(DockerRegistryTakenException.class)
    ResponseEntity<ErrorView> dockerRegistryTaken(DockerRegistryTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * A controller that answers with a bare declared status - the OIDC routes do, for the states that are neither
     * a domain refusal nor a bug: not configured, not signed in, issuer unreachable. Spring would honour such a
     * status on its own but answer with its own document, and a client that branches on the two-field shape sees
     * nothing; the code keeps the same vocabulary as every other refusal here.
     */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    ResponseEntity<ErrorView> declaredStatus(org.springframework.web.server.ResponseStatusException e) {
        HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
        if (status == null || status.is5xxServerError()) {
            log.error("unhandled request failure", e);
            return ResponseEntity.status(status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status)
                    .body(new ErrorView("the request failed; the server log has the reason", "INTERNAL_ERROR"));
        }
        String reason = e.getReason() == null ? "the request was refused with status " + status.value() : e.getReason();
        return ResponseEntity.status(status).body(new ErrorView(reason, declaredCode(status)));
    }

    /** The stable code a declared status carries; clients branch on it the way they branch on every other answer. */
    private static String declaredCode(HttpStatus status) {
        if (status == HttpStatus.NOT_FOUND) {
            return "NOT_FOUND";
        }
        if (status == HttpStatus.UNAUTHORIZED) {
            return "NOT_SIGNED_IN";
        }
        if (status == HttpStatus.FORBIDDEN) {
            return "FORBIDDEN";
        }
        return status.is5xxServerError() ? "INTERNAL_ERROR" : "INVALID_REQUEST";
    }

    /**
     * An invitation that cannot be used. 400 like a malformed request rather than 401 like a bad password:
     * the caller presented no identity, and the secret's four states (unknown, expired, accepted, revoked)
     * are deliberately one answer. Only the two refusals that name something the caller can act on - a weak
     * password and a login name that is already taken - say more, and they carry their own types.
     */
    @ExceptionHandler(InvitationRejectedException.class)
    ResponseEntity<ErrorView> rejectedInvitation(InvitationRejectedException e) {
        log.warn("invitation refused: {}", e.getMessage());
        return ResponseEntity.badRequest()
                .body(new ErrorView(
                        "this invitation cannot be used; ask the owner who sent it for a new one",
                        "INVITATION_INVALID"));
    }

    /**
     * A malformed request or a use case refusal that names its reason (an id that is not a UUID, a last-owner
     * suspension, a duplicate key). 400 with INVALID_REQUEST, the same shape every domain's base advice uses;
     * without this advice the same refusal surfaced as a 500.
     */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorView> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "INVALID_REQUEST"));
    }

    @ExceptionHandler(PipelineNotFoundException.class)
    ResponseEntity<ErrorView> pipelineNotFound(PipelineNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "PIPELINE_NOT_FOUND"));
    }

    @ExceptionHandler(PipelineLimitExceededException.class)
    ResponseEntity<ErrorView> pipelineLimit(PipelineLimitExceededException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_LIMIT_EXCEEDED"));
    }

    @ExceptionHandler(PipelineConflictException.class)
    ResponseEntity<ErrorView> pipelineConflict(PipelineConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_CONFLICT"));
    }

    @ExceptionHandler(PipelineHookRateLimitException.class)
    ResponseEntity<ErrorView> pipelineHookRateLimited(PipelineHookRateLimitException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "PIPELINE_HOOK_RATE_LIMITED"));
    }
}
