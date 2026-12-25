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

import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.usecase.BindOidcIdentityUseCase;
import com.lightningpom.identity.core.usecase.CreateUserUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberMfaUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberPasswordUseCase;
import com.lightningpom.identity.core.usecase.SetAccountStatusUseCase;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The routes that act on an account from outside it: making a person exist, handing a new password to a person
 * who cannot get to one, and stopping or restarting the person themselves.
 *
 * <p>Separate from {@code /tenants/members} because the questions are different: these two change a global
 * identity, that one changes who a tenant already knows. Conflating them would mean an endpoint that sometimes
 * creates and sometimes only links, and "did I just make an account or add a role" is not something an operator
 * should have to infer from a status code.
 *
 * <p>{@code /session/password} is the third credential route and deliberately lives on the other resource,
 * because it is the one where the caller is the subject: it proves a current secret, and this file's reset
 * cannot. Nothing in the URL of either is checked for that — each use case refuses the caller it is not for.
 */
@RestController
@RequestMapping(path = "/api/v1/users", produces = MediaType.APPLICATION_JSON_VALUE)
public class UserController {

    private final CreateUserUseCase createUser;
    private final ResetMemberPasswordUseCase resetMemberPassword;
    private final ResetMemberMfaUseCase resetMemberMfa;
    private final SetAccountStatusUseCase setAccountStatus;
    private final BindOidcIdentityUseCase bindings;

    private final Clock clock;

    public UserController(
            CreateUserUseCase createUser,
            ResetMemberPasswordUseCase resetMemberPassword,
            ResetMemberMfaUseCase resetMemberMfa,
            SetAccountStatusUseCase setAccountStatus,
            BindOidcIdentityUseCase bindings,
            Clock clock) {
        this.createUser = createUser;
        this.resetMemberPassword = resetMemberPassword;
        this.resetMemberMfa = resetMemberMfa;
        this.setAccountStatus = setAccountStatus;
        this.bindings = bindings;
        this.clock = clock;
    }

    /**
     * Creates an account with a role in the caller's current tenant. The response carries the identity fields
     * only: the stored password hash would be a second secret to protect and no client has a use for it.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedUser create(@AuthenticationPrincipal Principal caller, @RequestBody NewUser body) {
        UserAccount account = createUser.create(
                caller,
                body.loginName(),
                body.displayName(),
                body.password().toCharArray(),
                body.roleSet(),
                clock.instant());
        return new CreatedUser(
                account.id().toString(),
                account.loginName(),
                account.displayName(),
                body.roleSet().stream().map(Enum::name).sorted().toList());
    }

    /**
     * Puts a new password on somebody else's account — the route an operator needs when a person forgets the
     * secret they chose after being created.
     *
     * <p>204 and nothing back: the only fact the caller could not already get from the roster is that the write
     * happened, and echoing the new password into a response body would make this the one credential route
     * whose result ends up in a browser history. The named id is the roster's id, and the tenant it is checked
     * against is the session's, not a parameter — same rule as {@code /tenants/members/revoke}.
     *
     * <p>Two refusals a caller will meet and should not mistake for each other: 403 when the caller holds no
     * OWNER role, and 403 from the rotation gate when the caller's <em>own</em> password is still the one
     * somebody else chose. The second is deliberate — handing out passwords is not a job for an account that
     * has not taken its own secret yet — and both read differently in the body, so the operator can tell which
     * one they are.
     */
    @PostMapping(path = "/password/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@AuthenticationPrincipal Principal caller, @RequestBody PasswordReset body) {
        resetMemberPassword.reset(caller, body.userId(), body.password().toCharArray(), clock.instant());
    }

    public record PasswordReset(String userId, String password) {

        public PasswordReset {
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("userId is required: it is the id the roster shows");
            }
            if (password == null || password.isBlank()) {
                throw new IllegalArgumentException("password is required: a reset with no secret would leave "
                        + "the account exactly as locked as it was");
            }
        }
    }

    /**
     * Clears somebody else's second factor after they lose the authenticator. This is the rescue half of the
     * OWNER/OPERATOR requirement: without it a lost device is a permanent lockout.
     *
     * <p>Same reach rule as the password reset — the named id must hold a role in the caller's tenant, and both
     * "no such account" and "not one of yours" answer with one sentence. The use case refuses a self-reset,
     * because removing your own factor must prove a current code.
     */
    @PostMapping(path = "/mfa/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetMfa(@AuthenticationPrincipal Principal caller, @RequestBody AccountReference body) {
        resetMemberMfa.reset(caller, body.userId(), clock.instant());
    }

    /**
     * Stops a person from signing in — the counterpart of the reset above, and the reason that reset is not a
     * dead end: a suspended account can be reinstated by the same kind of operator who suspended it.
     *
     * <p>Two routes rather than one with a status in the body, because the two directions are different
     * judgements to read in a log and different mistakes to make; {@code /tenants/members} and its
     * {@code /revoke} twin already set that shape. Same 204-and-nothing-back rule as the reset, and the same
     * refusal when the named id is not this tenant's to touch.
     *
     * <p><b>The refusal that will surprise an operator is 400, not 403.</b> Suspending the last active owner of
     * a tenant is refused because it would leave nobody — including the person being suspended — able to undo
     * it, which is the same state {@code /tenants/members/revoke} protects against by other means. The caller
     * does hold the permission; it is the resulting state that is not allowed, and only 400 says so honestly.
     *
     * <p><b>What this does not do is end a session immediately.</b> The operator session
     * registry exists and {@code SetAccountStatusUseCase} ends every session the person holds in every tenant;
     * the next request carrying one is refused. An already-open terminal WebSocket is still closed only when it
     * next handshakes.
     */
    @PostMapping(path = "/disable", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@AuthenticationPrincipal Principal caller, @RequestBody AccountReference body) {
        setAccountStatus.disable(caller, body.userId(), clock.instant());
    }

    @PostMapping(path = "/enable", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void enable(@AuthenticationPrincipal Principal caller, @RequestBody AccountReference body) {
        setAccountStatus.enable(caller, body.userId(), clock.instant());
    }

    /**
     * Removes the external identity an account signs in with, in the tenant the caller stands in.
     *
     * <p>The repair half of {@code /me/oidc-bind}: a binding made against the wrong account, or one an IDP
     * recycled, would otherwise be permanent. Unbinding is not a deletion of the person - the local credential
     * stays - and every session the account holds ends, because a binding that was wrong was also a working way
     * in. Owners only, same reach rule as the password reset.
     */
    @PostMapping(path = "/oidc/unbind", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unbindOidc(@AuthenticationPrincipal Principal caller, @RequestBody OidcBinding body) {
        bindings.unbind(caller, body.userIdValue(), body.issuer(), clock.instant());
    }

    /** The account plus the issuer whose binding is being removed; an issuer is a URL, so it travels in the body. */
    public record OidcBinding(String userId, String issuer) {

        public OidcBinding {
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("userId is required: it is the id the roster shows");
            }
            if (issuer == null || issuer.isBlank()) {
                throw new IllegalArgumentException("issuer is required: it is the value the sign-in log names");
            }
            try {
                UUID.fromString(userId);
            } catch (IllegalArgumentException _) {
                throw new IllegalArgumentException("userId must be the account id the roster shows");
            }
        }

        UUID userIdValue() {
            return UUID.fromString(userId);
        }
    }

    public record AccountReference(String userId) {

        public AccountReference {
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("userId is required: it is the id the roster shows");
            }
        }
    }

    public record NewUser(String loginName, String displayName, String password, List<String> roles) {

        public NewUser {
            if (loginName == null || loginName.isBlank()) {
                throw new IllegalArgumentException("loginName is required");
            }
            if (password == null || password.isBlank()) {
                throw new IllegalArgumentException("password is required: an account with no secret "
                        + "cannot sign in and is not created as a placeholder");
            }
            if (roles == null || roles.isEmpty()) {
                throw new IllegalArgumentException("roles must name at least one role");
            }
        }

        public Set<Role> roleSet() {
            return Set.copyOf(roles.stream().map(Role::parse).toList());
        }
    }

    public record CreatedUser(String id, String loginName, String displayName, List<String> roles) {}
}
