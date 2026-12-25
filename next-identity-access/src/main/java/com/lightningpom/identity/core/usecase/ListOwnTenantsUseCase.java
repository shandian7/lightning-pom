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

import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.identity.UserStore.Membership;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.util.Objects;
import java.util.Optional;

/**
 * The tenants a person can stand in, what they would be able to do there, and what each one is called.
 *
 * <p>No action is checked, and that is deliberate rather than an oversight. Every other read in this project
 * asks "may this caller read <em>this tenant</em>'s data", and answers it from the tenant the caller already
 * carries. This question has no tenant argument: it asks about the caller's own memberships, so the answer is
 * bounded by who is asking, not by a permission. Widen it to "list tenants" and it would need an action, and
 * a refusal would have to be indistinguishable from a 404 for a reason nobody can see.
 *
 * <p>The names are read once per row of that same list, so the read inherits the bound: the tenant ids come
 * from the caller's memberships, never from anything the caller typed. {@link TenantStore#displayNameOf} is the
 * only production path that asks a tenant what it is called.
 *
 * <p>Not written into the audit chain, in line with reads generally: this list is derived from data the chain
 * already contains, and answering it changes nothing.
 */
public final class ListOwnTenantsUseCase {

    private final UserStore users;
    private final TenantStore tenants;

    public ListOwnTenantsUseCase(UserStore users, TenantStore tenants) {
        this.users = users;
        this.tenants = tenants;
    }

    /**
     * One page of the caller's own memberships. The page is cut on distinct tenants by the store, so
     * a person holding two roles in one tenant still counts as one row; the exact total is the number of
     * memberships, so the console can jump between pages.
     */
    public PageResult<TenantListing> page(Principal caller, PageRequest request, String query) {
        return users.pageMembershipsOf(caller.userId(), request, query)
                .map(membership -> new TenantListing(
                        membership, tenants.displayNameOf(membership.tenant()), tenants.statusOf(membership.tenant())));
    }

    /**
     * One row of the list, with the name the registry holds for that tenant. Empty is a fact and not a gap:
     * {@code TenantId.STANDALONE} is bootstrapped without a row in {@code tenant}, so it has never been called
     * anything. Saying so here lets the surface answer "no name on record" instead of inventing a label - which
     * is the difference this port method exists to make visible.
     */
    public record TenantListing(Membership membership, Optional<String> displayName, TenantStatus status) {

        public TenantListing {
            Objects.requireNonNull(membership, "membership");
            displayName = displayName == null ? Optional.empty() : displayName;
            Objects.requireNonNull(status, "status");
        }
    }
}
