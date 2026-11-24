package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.controlplane.oidc.OidcProtocolException;
import com.lightningpom.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.core.identity.InvitationRejectedException;
import com.lightningpom.core.identity.MfaAlreadyEnrolledException;
import com.lightningpom.core.identity.MfaChallengeRequiredException;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.identity.MfaEnrollmentSupersededException;
import com.lightningpom.core.identity.MfaNotEnrolledException;
import com.lightningpom.core.identity.MfaNotPendingException;
import com.lightningpom.core.identity.MfaUnavailableException;
import com.lightningpom.core.identity.MfaVerifyThrottledException;
import com.lightningpom.core.identity.OidcLoginRejectedException;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.usecase.ChangePasswordUseCase;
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
}
