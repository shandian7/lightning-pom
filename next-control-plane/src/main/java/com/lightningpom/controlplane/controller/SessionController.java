package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.security.OidcMfaGuard;
import com.lightningpom.controlplane.security.OperatorLoginToken;
import com.lightningpom.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.MfaStatus;
import com.lightningpom.core.identity.OperatorDisplayNameUseCase;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.core.usecase.ChangePasswordUseCase;
import com.lightningpom.core.usecase.EvictOperatorSessionUseCase;
import com.lightningpom.core.usecase.ListOperatorSessionsUseCase;
import com.lightningpom.core.usecase.MfaStatusUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's own session: open it, read it, close it - and, since {@code T205}, the tenant's online
 * sessions and the one route that ends somebody else's.
 *
 * <p>{@code POST /api/v1/logout} is handled by Spring Security's logout filter rather than a method
 * here, because invalidating a session is that filter's job and re-implementing it is how a delivery
 * ends up with two definitions of "signed out". The registry row is removed by a logout handler on the same
 * filter, before the session is invalidated.
 *
 * <p>The two management routes are OWNER-only through the action table, not through a URL check. They answer in
 * the list envelope the other tenant-scoped lists use, and the session id they expose is the registry's public
 * id - never the token or its digest.
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class SessionController {

    private final AuthenticationManager authenticationManager;
    private final OperatorSessionEstablisher establisher;
    private final ChangePasswordUseCase passwords;
    private final AwaitingPasswordChangeUseCase awaiting;
    private final MfaStatusUseCase mfaStatus;
    private final ListOperatorSessionsUseCase listSessions;
    private final EvictOperatorSessionUseCase evictSession;
    private final OperatorDisplayNameUseCase displayNames;

    private final Clock clock;

    public SessionController(
            AuthenticationManager authenticationManager,
            OperatorSessionEstablisher establisher,
            ChangePasswordUseCase changePassword,
            AwaitingPasswordChangeUseCase awaiting,
            MfaStatusUseCase mfaStatus,
            ListOperatorSessionsUseCase listSessions,
            EvictOperatorSessionUseCase evictSession,
            OperatorDisplayNameUseCase displayNames,
            Clock clock) {
        this.authenticationManager = authenticationManager;
        this.establisher = establisher;
        this.passwords = changePassword;
        this.awaiting = awaiting;
        this.mfaStatus = mfaStatus;
        this.listSessions = listSessions;
        this.evictSession = evictSession;
        this.displayNames = displayNames;
        this.clock = clock;
    }

    /**
     * A failed login returns 401 with one message and no session. The password is wiped in a finally
     * block: the copy Jackson built while parsing the body is the only one this process keeps after the
     * verifier has been computed.
     *
     * <p>The successful sign-in is written into the audit chain here rather than inside the provider:
     * the provider proves a credential, and only the transport knows this happened to a session that is
     * now live.
     */
    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public OperatorView login(
            @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        try {
            Authentication authenticated = authenticationManager.authenticate(new OperatorLoginToken(
                    body.loginName(),
                    body.password(),
                    body.tenantOrStandalone(),
                    request.getRemoteAddr(),
                    body.code()));

            establisher.establish(authenticated, request.getRemoteAddr(), null, false, request, response);

            Principal caller = (Principal) authenticated.getPrincipal();
            // Reported at the moment the session is made, not only when someone asks: a person signing in with
            // a password their administrator chose learns that here, rather than by being refused later.
            return OperatorView.of(
                    caller, awaiting.awaiting(caller), mfaStatus.status(caller), false, displayNameOf(caller));
        } finally {
            if (body.password() != null) {
                Arrays.fill(body.password(), '\0');
            }
        }
    }

    /**
     * Replaces the caller's own password. No action is checked, because there is no tenant resource here:
     * whose credential changes is named by the session, not by the request body.
     *
     * <p>204 rather than a body describing the change — the only thing worth returning about a password is
     * that there is nothing to return. The current password is required, and getting it wrong answers 403 so a
     * mistyped secret reads differently from a new password that broke the length rule.
     *
     * <p>Since {@code T209} every other session of this account ends in the same transaction. The digest of the
     * session making the call is read here - the use case has no request - so the browser that just proved the
     * current password keeps working while every other one meets the new credential at its next request.
     */
    @PostMapping(path = "session/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(
            @AuthenticationPrincipal Principal caller, @RequestBody PasswordChange body, HttpSession session) {
        Object token = session.getAttribute(SessionTokens.ATTRIBUTE);
        String digest = token instanceof String value && !value.isBlank() ? SessionTokens.digestOf(value) : null;
        passwords.change(
                caller, body.current().toCharArray(), body.newPassword().toCharArray(), digest, clock.instant());
    }

    public record PasswordChange(String current, String newPassword) {

        public PasswordChange {
            if (current == null || current.isBlank()) {
                throw new IllegalArgumentException("current is required: the change proves who is typing, "
                        + "not only that somebody logged in earlier");
            }
            if (newPassword == null || newPassword.isBlank()) {
                throw new IllegalArgumentException("newPassword is required");
            }
        }
    }

    @GetMapping("/session")
    public OperatorView current(@AuthenticationPrincipal Principal caller, HttpSession session) {
        return OperatorView.of(
                caller,
                awaiting.awaiting(caller),
                mfaStatus.status(caller),
                session.getAttribute(OidcMfaGuard.PENDING_ATTRIBUTE) != null,
                displayNameOf(caller));
    }

    /** The account's display name when set, else its login name; {@code null} lets the client fall back to the id. */
    private String displayNameOf(Principal caller) {
        try {
            return displayNames.of(UUID.fromString(caller.id()));
        } catch (IllegalArgumentException absent) {
            return null;
        }
    }

    /**
     * One page of the sessions currently open in this tenant. {@code current} is one-based and {@code size}
     * defaults to 20 with 200 as the ceiling; the store filters to sessions active inside the online window
     * (and to the caller's data scope) before the page is cut, so {@code total} counts that window, not the
     * whole table.
     */
    @GetMapping("/sessions")
    public PageResult<SessionView> sessions(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listSessions
                .page(caller, clock.instant(), PageRequest.of(current, size))
                .map(SessionView::of);
    }

    /**
     * Ends one session by the public id the list shows. 204 and nothing back, like the member routes: the fact
     * that the row is gone is the whole answer. The next request carrying that session is refused by the
     * session filter, which is also why this route can end the caller's own session and still return normally.
     */
    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void evict(@AuthenticationPrincipal Principal caller, @PathVariable String sessionId) {
        evictSession.evict(caller, sessionId, clock.instant());
    }

    /**
     * One row of the online list. Timestamps are epoch millis like every other read; {@code id} is the public
     * session id the eviction route takes, never the token.
     */
    public record SessionView(
            String id,
            String userId,
            String loginName,
            String displayName,
            long createdAtEpochMillis,
            long lastSeenAtEpochMillis) {

        static SessionView of(SessionRegistry.Session session) {
            return new SessionView(
                    session.id().toString(),
                    session.userId().toString(),
                    session.loginName(),
                    session.displayName(),
                    session.createdAt().toEpochMilli(),
                    session.lastSeenAt().toEpochMilli());
        }
    }

    /**
     * The CSRF token a client needs before it can POST anything, and the names it must present it under.
     *
     * <p>Reading the token is what makes Spring Security put one in the session, which is why this
     * endpoint exists at all: an API whose only anonymous endpoint is the login form would otherwise
     * have no way for a client to obtain a token without first guessing at filter internals.
     */
    @GetMapping("/csrf")
    public CsrfView csrf(HttpServletRequest request) {
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (token == null) {
            throw new IllegalStateException("csrf filter is not in the chain");
        }
        return new CsrfView(token.getToken(), token.getHeaderName(), token.getParameterName());
    }

    public record CsrfView(String token, String headerName, String parameterName) {}

    /**
     * {@code tenant} is optional: a standalone deployment has one tenant and does not need to be told
     * which one. Passing it is only meaningful once a person can belong to several, and a tenant the
     * caller has no role in is refused the same way a wrong password is.
     *
     * <p>{@code code} is the second factor. The first attempt omits it; an enrolled account answers
     * {@code MFA_REQUIRED}, and the browser re-submits the same credentials with the six-digit code. Keeping it
     * on the same route means the password is proved again rather than a half-authenticated ticket being minted.
     */
    public record LoginRequest(String loginName, char[] password, String tenant, String code) {

        public LoginRequest {
            if (loginName == null || loginName.isBlank()) {
                throw new IllegalArgumentException("loginName is required");
            }
        }

        public TenantId tenantOrStandalone() {
            return tenant == null || tenant.isBlank() ? TenantId.STANDALONE : TenantId.parse(tenant);
        }
    }

    /**
     * {@code passwordChangeRequired} is here so the answer is readable before a client has to be refused for
     * it: the guard blocks everything else, and a login that returns 200 with no hint of what happens next is
     * a login whose client finds out by trial and error.
     *
     * <p>{@code mfaEnrolled} and {@code mfaEnrollmentRequired} are read live from the registration table. The
     * second means the session exists but is confined to the enrollment routes by {@code MfaEnrollmentGuard};
     * it is reported here for the same reason as the password flag.
     */
    public record OperatorView(
            String id,
            String tenant,
            List<String> roles,
            boolean passwordChangeRequired,
            boolean mfaEnrolled,
            boolean mfaEnrollmentRequired,
            boolean mfaVerifyRequired,
            String displayName) {

        static OperatorView of(
                Principal principal,
                boolean passwordChangeRequired,
                MfaStatus mfa,
                boolean mfaVerifyRequired,
                String displayName) {
            return new OperatorView(
                    principal.id(),
                    principal.tenant().toString(),
                    principal.roles().stream().map(Enum::name).sorted().toList(),
                    passwordChangeRequired,
                    mfa.enrolled(),
                    mfa.required() && !mfa.enrolled(),
                    mfaVerifyRequired,
                    displayName);
        }
    }
}
