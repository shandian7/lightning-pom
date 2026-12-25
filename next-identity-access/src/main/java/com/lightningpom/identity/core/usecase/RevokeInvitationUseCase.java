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

import com.lightningpom.core.Uuids;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Takes back an invitation that has not been accepted.
 *
 * <p>Three states, three answers, because "the request did nothing" is not one fact:
 * an unknown id and another tenant's id both answer with the generic "not a pending invitation here" sentence;
 * an already accepted invitation is refused, because the account exists now and revoking the row it came from
 * would pretend otherwise; an already revoked invitation is answered as success without writing anything, since
 * retrying a revoke is not a second decision.
 */
public final class RevokeInvitationUseCase {

    public static final String ACTION = "identity.invitation.revoke";

    private final AccountInvitationStore invitations;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public RevokeInvitationUseCase(AccountInvitationStore invitations, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.invitations = Objects.requireNonNull(invitations, "invitations");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public void revoke(Principal caller, String invitationId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_INVITATIONS, caller.tenant());

        UUID id = Uuids.invitation(invitationId);
        InvitationRecord record = invitations
                .findById(id, caller.tenant())
                .orElseThrow(() -> new IllegalArgumentException(
                        "no invitation with that id is pending in the tenant you are standing in"));
        RoleBasedAuthorizer.requireRow(
                caller,
                Action.MANAGE_INVITATIONS,
                ResourceType.INVITATION,
                caller.tenant(),
                record.id(),
                record.createdBy());
        if (record.acceptedAt() != null) {
            throw new IllegalArgumentException(
                    "this invitation has already been accepted; revoking it would not remove the account it created");
        }
        if (record.revokedAt() != null) {
            return;
        }

        unitOfWork.run(() -> {
            if (invitations.revoke(id, caller.tenant(), now) == 0) {
                // Lost a race with an acceptance between the read above and this write. The acceptance wins:
                // the account exists, and saying "revoked" would be a lie the next read contradicts.
                throw new IllegalArgumentException("this invitation was accepted before the revoke reached it");
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + record.loginName(),
                    AuditDetails.of("username", record.loginName(), "outcome", "revoked"),
                    now));
            return null;
        });
    }
}
