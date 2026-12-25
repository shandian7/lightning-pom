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
package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The one-shot invitations that let a named person become a member of a tenant.
 *
 * <p>A row is not an account: nothing is written to {@code app_user} until somebody accepts, so an invitation
 * that expires or is revoked leaves no half-created identity and does not hold a globally unique login name.
 *
 * <p>Lookup during acceptance is by digest alone, and that is deliberate rather than sloppy: the person
 * accepting is not signed in and cannot name a tenant, so the row has to answer which tenant the invitation
 * belongs to. They never get to choose it.
 */
public interface AccountInvitationStore {

    void save(InvitationRecord record);

    /** Empty when no invitation has that digest. The unique index is what makes that exactly one answer. */
    Optional<InvitationRecord> find(String digest);

    /**
     * One invitation by its public id, bounded to a tenant. Used by the revoke path, which has to tell
     * "already accepted" (a refusal) from "already revoked" (nothing left to do) before writing anything.
     */
    Optional<InvitationRecord> findById(UUID id, TenantId tenant);

    /**
     * One page of the tenant's live invitations for a caller's row scope, newest first. Expired
     * rows are included: an OWNER looking at this list needs to see the invitation that ran out rather
     * than wonder where it went, and the caller marks them with {@link InvitationRecord#expired}. The
     * JDBC adapter counts and pages in the database; an adapter without one uses
     * {@link com.lightningpom.core.page.PageSlices#of}. INVITATION has no owner column, so SELF
     * contributes nothing.
     */
    PageResult<InvitationRecord> pageInTenant(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request);

    /**
     * Marks one invitation revoked, bounded to the tenant the caller is standing in.
     *
     * @return rows written; zero means the id was not a live invitation of that tenant
     */
    int revoke(UUID id, TenantId tenant, Instant now);

    /**
     * Atomically claims an invitation: sets {@code accepted_at} only while the row is unaccepted, unrevoked and
     * unexpired. Returns rows written, so exactly one of two simultaneous acceptors gets 1.
     *
     * <p>The expiry comparison belongs in the same statement as the claim: reading it a moment earlier leaves a
     * window in which an invitation expires and is still redeemed.
     */
    int redeem(UUID id, String digest, Instant now);
}
