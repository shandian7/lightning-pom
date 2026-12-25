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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.controlplane.security.OperatorAuthenticationProvider;
import com.lightningpom.identity.controlplane.security.OperatorSessionEstablisher;
import com.lightningpom.identity.core.identity.AcceptInvitationUseCase;
import com.lightningpom.identity.core.identity.OperatorDisplayNameUseCase;
import com.lightningpom.identity.core.usecase.AwaitingPasswordChangeUseCase;
import com.lightningpom.identity.core.usecase.CreateInvitationUseCase;
import com.lightningpom.identity.core.usecase.ListInvitationsUseCase;
import com.lightningpom.identity.core.usecase.MfaStatusUseCase;
import com.lightningpom.identity.core.usecase.RevokeInvitationUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
 * The invitation surface: three routes an OWNER calls and one the invited person calls before they are anybody.
 *
 * <p>The accepting route is public, like {@code /api/v1/login} and for the same reason: the caller has no
 * identity to present, only a secret minted for them. It is the one place in this delivery where an account is
 * written without a {@code Principal}, so the request body carries nothing but the code and the chosen password
 * - the tenant, login name, display name and roles all come from the invitation row.
 *
 * <p>The secret appears in the creation response and in no other answer. The list shows ids, names, roles and
 * deadlines; the digest is not exposed because it is the lookup key, and a key that can be read is a key that
 * can be attacked offline.
 */
@RestController
@RequestMapping(path = "/api/v1/invitations", produces = MediaType.APPLICATION_JSON_VALUE)
public class InvitationController {

    private final CreateInvitationUseCase create;
    private final ListInvitationsUseCase list;
    private final RevokeInvitationUseCase revoke;
    private final AcceptInvitationUseCase accept;
    private final AwaitingPasswordChangeUseCase awaiting;
    private final MfaStatusUseCase mfaStatus;
    private final OperatorSessionEstablisher establisher;
    private final OperatorDisplayNameUseCase displayNames;
    private final Clock clock;

    public InvitationController(
            CreateInvitationUseCase create,
            ListInvitationsUseCase list,
            RevokeInvitationUseCase revoke,
            AcceptInvitationUseCase accept,
            AwaitingPasswordChangeUseCase awaiting,
            MfaStatusUseCase mfaStatus,
            OperatorSessionEstablisher establisher,
            OperatorDisplayNameUseCase displayNames,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.revoke = revoke;
        this.accept = accept;
        this.awaiting = awaiting;
        this.mfaStatus = mfaStatus;
        this.establisher = establisher;
        this.displayNames = displayNames;
        this.clock = clock;
    }

    /**
     * Mints one invitation. {@code ttlHours} defaults to 72 and is bounded by the use case rather than by this
     * controller, so the rule lives in one place and a direct caller of the use case meets the same one.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationCreated create(
            @AuthenticationPrincipal Principal caller, @RequestBody CreateInvitationRequest body) {
        return InvitationCreated.of(create.create(
                caller, body.loginName(), body.displayName(), body.roleSet(), body.ttl(), clock.instant()));
    }

    /**
     * The creation answer, declared here rather than reusing the use case's record: the contract generator reads
     * the controller package, and a type it cannot see is a field the frontend's own type check has to guess at.
     */
    public record InvitationCreated(String id, String code, long expiresAtEpochMillis) {

        static InvitationCreated of(CreateInvitationUseCase.Issued issued) {
            return new InvitationCreated(
                    issued.id().toString(), issued.code(), issued.expiresAt().toEpochMilli());
        }
    }

    /**
     * The invitations still waiting in this tenant. Expired rows are included and flagged: an inviter needs to
     * see that the one they sent ran out.
     */
    @GetMapping
    public PageResult<InvitationView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, clock.instant(), PageRequest.of(current, size)).map(InvitationView::of);
    }

    @DeleteMapping("/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal Principal caller, @PathVariable String invitationId) {
        revoke.revoke(caller, invitationId, clock.instant());
    }

    /**
     * Accepts an invitation and signs the new account in. The session is built through the same establisher the
     * password and OIDC routes use, so the registry row, the container id rotation and the {@code identity.login}
     * event stay one definition of "signed in". The account's status is read back through the same two use cases
     * every other login answer uses, so an invited OPERATOR meets the MFA gate exactly like anybody else.
     */
    @PostMapping(path = "/accept", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public OperatorView accept(
            @RequestBody AcceptRequest body, HttpServletRequest request, HttpServletResponse response) {
        char[] password = body.password().toCharArray();
        try {
            AcceptInvitationUseCase.Accepted accepted = accept.accept(body.code(), password, clock.instant());
            Principal principal =
                    new Principal(accepted.account().id().toString(), accepted.tenant(), accepted.roles());
            Authentication authenticated = UsernamePasswordAuthenticationToken.authenticated(
                    principal, null, OperatorAuthenticationProvider.authorities(accepted.roles()));
            establisher.establish(authenticated, request.getRemoteAddr(), null, false, request, response);
            return OperatorView.of(
                    principal,
                    awaiting.awaiting(principal),
                    mfaStatus.status(principal),
                    false,
                    displayNames.of(accepted.account().id()));
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    public record CreateInvitationRequest(String loginName, String displayName, List<String> roles, Integer ttlHours) {

        public CreateInvitationRequest {
            if (loginName == null || loginName.isBlank()) {
                throw new IllegalArgumentException("loginName is required: it is the name the invited person"
                        + " will sign in with, and it cannot be chosen at acceptance time");
            }
            if (roles == null || roles.isEmpty()) {
                throw new IllegalArgumentException("roles must name at least one role");
            }
        }

        Duration ttl() {
            return ttlHours == null ? CreateInvitationUseCase.DEFAULT_TTL : Duration.ofHours(ttlHours);
        }

        Set<Role> roleSet() {
            return Set.copyOf(roles.stream().map(Role::parse).toList());
        }
    }

    public record AcceptRequest(String code, String password) {

        public AcceptRequest {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("code is required: it is the invitation this account comes from");
            }
            if (password == null || password.isBlank()) {
                throw new IllegalArgumentException(
                        "password is required: the invitation creates an account that" + " signs in locally");
            }
        }
    }

    /** One pending invitation. No digest and no secret: the id is what revoke takes and what the list shows. */
    public record InvitationView(
            String id,
            String loginName,
            String displayName,
            List<String> roles,
            String createdBy,
            long createdAtEpochMillis,
            long expiresAtEpochMillis,
            boolean expired) {

        static InvitationView of(ListInvitationsUseCase.View view) {
            return new InvitationView(
                    view.id().toString(),
                    view.loginName(),
                    view.displayName(),
                    view.roles().stream().map(Enum::name).sorted().toList(),
                    view.createdBy(),
                    view.createdAt().toEpochMilli(),
                    view.expiresAt().toEpochMilli(),
                    view.expired());
        }
    }
}
