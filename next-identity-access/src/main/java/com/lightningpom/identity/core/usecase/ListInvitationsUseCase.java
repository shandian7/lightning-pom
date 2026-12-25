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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The invitations still waiting in the caller's tenant.
 *
 * <p>Read and write share one action rather than the {@code READ_SESSIONS}/{@code EVICT_SESSION} split: the
 * list says who is about to become what in this tenant, which is roster material, and there is no second class
 * of reader who should see it but not manage it.
 *
 * <p>Expired rows are shown with a flag rather than hidden. An OWNER who sent one on Friday and looks again on
 * Tuesday needs to see that it ran out; a list that quietly dropped it would look like it had been accepted.
 * The digest is never part of the answer.
 */
public final class ListInvitationsUseCase {

    private final AccountInvitationStore invitations;

    public ListInvitationsUseCase(AccountInvitationStore invitations) {
        this.invitations = Objects.requireNonNull(invitations, "invitations");
    }

    public record View(
            UUID id,
            String loginName,
            String displayName,
            Set<Role> roles,
            String createdBy,
            Instant createdAt,
            Instant expiresAt,
            boolean expired) {}

    /** One page of the same list; the scope is pushed into the store so the total is the visible count. */
    public PageResult<View> page(Principal caller, Instant now, PageRequest request) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.MANAGE_INVITATIONS, ResourceType.INVITATION);
        return invitations
                .pageInTenant(caller.tenant(), scope, caller.id(), request)
                .map(record -> new View(
                        record.id(),
                        record.loginName(),
                        record.displayName(),
                        record.roles(),
                        record.createdBy(),
                        record.createdAt(),
                        record.expiresAt(),
                        record.expired(now)));
    }
}
