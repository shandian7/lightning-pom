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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.InvitationCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Taking an invitation back.
 *
 * <p>Already revoked is success without a second event (retrying a revoke is not a second decision); already
 * accepted is a refusal (the account exists, and revoking the row it came from would not remove it); another
 * tenant's id is the same sentence as an unknown one.
 */
class RevokeInvitationUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

    @Test
    void aPendingInvitationIsRevokedAndRecorded() {
        Fixture fixture = new Fixture();
        InvitationRecord record = fixture.invite("alice");

        fixture.revoke.revoke(owner(), record.id().toString(), NOW);

        assertTrue(fixture.invitations.byId(record.id()).orElseThrow().revokedAt() != null);
        assertEquals(
                List.of(RevokeInvitationUseCase.ACTION),
                fixture.audit.events.stream().map(AuditEvent::action).toList());
        assertTrue(fixture.audit.events.getFirst().target().contains("alice"));
    }

    @Test
    void revokingTwiceIsSuccessWithoutASecondEvent() {
        Fixture fixture = new Fixture();
        InvitationRecord record = fixture.invite("alice");
        fixture.revoke.revoke(owner(), record.id().toString(), NOW);

        fixture.revoke.revoke(owner(), record.id().toString(), NOW.plusSeconds(1));

        assertEquals(1, fixture.audit.events.size(), "the second call is the same decision, not a new one");
    }

    @Test
    void anAcceptedInvitationCannotBeRevoked() {
        Fixture fixture = new Fixture();
        InvitationRecord record = fixture.invite("alice");
        fixture.invitations.forceState(record.id(), NOW, null);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.revoke.revoke(owner(), record.id().toString(), NOW));
        assertTrue(refused.getMessage().contains("accepted"), refused.getMessage());
        assertEquals(0, fixture.audit.events.size());
    }

    @Test
    void anUnknownIdAndAnotherTenantsIdAnswerTheSameSentence() {
        Fixture fixture = new Fixture();
        InvitationRecord record = fixture.invite("alice");

        IllegalArgumentException unknown = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.revoke.revoke(owner(), UUID.randomUUID().toString(), NOW));
        IllegalArgumentException elsewhere = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.revoke.revoke(
                        new Principal(
                                UUID.randomUUID().toString(),
                                new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b3")),
                                Set.of(Role.OWNER)),
                        record.id().toString(),
                        NOW));

        assertEquals(unknown.getMessage(), elsewhere.getMessage());
    }

    @Test
    void anOperatorCannotRevoke() {
        Fixture fixture = new Fixture();
        InvitationRecord record = fixture.invite("alice");

        assertThrows(
                AuthorizationException.class,
                () -> fixture.revoke.revoke(
                        new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OPERATOR)),
                        record.id().toString(),
                        NOW));
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OWNER));
    }

    private static final class Fixture {

        final InMemoryAccountInvitationStore invitations = new InMemoryAccountInvitationStore();
        final RecordingAudit audit = new RecordingAudit();
        final RevokeInvitationUseCase revoke =
                new RevokeInvitationUseCase(invitations, audit, NoTransactionUnitOfWork.INSTANCE);

        InvitationRecord invite(String loginName) {
            InvitationCode code = InvitationCode.issue(Duration.ofHours(72), NOW);
            InvitationRecord record = new InvitationRecord(
                    UUID.randomUUID(),
                    code.digest(),
                    HOME,
                    loginName,
                    loginName.toUpperCase(Locale.ROOT),
                    Set.of(Role.OPERATOR),
                    UUID.randomUUID().toString(),
                    NOW,
                    NOW.plus(Duration.ofHours(72)),
                    null,
                    null);
            invitations.save(record);
            return record;
        }
    }
}
