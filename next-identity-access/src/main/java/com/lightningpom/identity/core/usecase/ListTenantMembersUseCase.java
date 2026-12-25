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

import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.Objects;

/**
 * Who is in the tenant the caller is standing in.
 *
 * <p>It exists because the two membership endpoints already shipped are keyed by a user id that nothing in the
 * delivery would show you: {@code /tenants/members} and its revoke twin both take an id, and the only place an
 * operator could have obtained one is the response of an earlier create call. An endpoint you cannot feed the
 * output of another endpoint is not a workflow, it is a memory test.
 *
 * <p>Reading membership is granted to OWNER, not inherited from {@code MANAGE_MEMBERSHIP}: the list names who
 * holds power in a tenant, so it is its own question with its own answer, and the deployment already keeps
 * read actions separate from write actions ({@code READ_TRANSFERS} is not {@code CANCEL_TRANSFER}). Widening it
 * later — to OPERATOR, or to everyone in the tenant — is a decision somebody will have to make on purpose.
 *
 * <p>No audit event: reads are not chained anywhere in this surface, and a list that an operator refreshes to
 * decide would flood the chain with non-events. The chain records changes, not glances.
 */
public final class ListTenantMembersUseCase {

    private final UserStore users;

    public ListTenantMembersUseCase(UserStore users) {
        this.users = Objects.requireNonNull(users, "users");
    }

    /** One page of the roster; SELF means the caller's own membership row. */
    public PageResult<UserStore.TenantMember> page(Principal caller, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_MEMBERSHIP, ResourceType.MEMBERSHIP);
        return users.pageMembersIn(caller.tenant(), scope, caller.id(), request);
    }
}
