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
package com.lightningpom.audit.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Whole-chain verification, tested across page boundaries on purpose.
 *
 * <p>Verifying page two on its own reports its first entry as broken, because that entry's predecessor
 * lives on page one. That is the mistake this file exists to keep from coming back.
 */
class VerifyAuditChainUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-02T09:00:00Z");

    private final Principal owner = new Principal("operator", TENANT, Set.of(Role.OWNER));

    @Test
    void aChainSplitAcrossPagesStillVerifiesAsIntact() {
        RecordingAudit audit = new RecordingAudit(chain(7));

        VerifyAuditChainUseCase.AuditHealth health = new VerifyAuditChainUseCase(audit, 3, 1_000).verify(owner, TENANT);

        assertTrue(health.intact(), "no page boundary is a violation");
        assertEquals(7, health.events());
        assertTrue(health.complete());
    }

    @Test
    void aRewrittenEventIsReportedAtTheSequenceWhereItChanged() {
        List<AuditChainEntry> entries = new ArrayList<>(chain(5));
        AuditChainEntry tampered = entries.get(3);
        AuditEvent rewritten = new AuditEvent(
                tampered.event().id(),
                tampered.event().tenant(),
                tampered.event().actor(),
                tampered.event().action(),
                tampered.event().target(),
                "the detail was edited",
                tampered.event().occurredAt());
        entries.set(3, new AuditChainEntry(tampered.seq(), rewritten, tampered.hash(), tampered.prevHash()));

        VerifyAuditChainUseCase.AuditHealth health =
                new VerifyAuditChainUseCase(new RecordingAudit(entries), 2, 1_000).verify(owner, TENANT);

        assertEquals(4L, health.brokenAtSeq(), "the fourth row no longer matches its own hash");
        assertTrue(!health.intact());
    }

    @Test
    void stoppingAtTheCapSaysItDidNotFinish() {
        VerifyAuditChainUseCase.AuditHealth health =
                new VerifyAuditChainUseCase(new RecordingAudit(chain(10)), 2, 4).verify(owner, TENANT);

        assertEquals(4, health.events());
        assertTrue(!health.complete(), "a partial walk must not report completeness");
        assertTrue(health.intact(), "what it did read was intact");
    }

    @Test
    void aPrincipalWithoutTheGrantCannotAskForVerification() {
        Principal nobody = new Principal("anonymous", TENANT, Set.of());

        assertThrows(
                AuthorizationException.class,
                () -> new VerifyAuditChainUseCase(new RecordingAudit(chain(1)), 2, 10).verify(nobody, TENANT));
    }

    @Test
    void aRowRestrictedReaderCannotClaimTheWholeChainIsIntact() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        // A custom role that may read only some audit rows can still page a trail, but it cannot verify a
        // hash chain whose other links it is not allowed to see.
        scopes.put(ResourceType.AUDIT_EVENT, new ResolvedScope(false, true, Set.of()));
        PermissionContext.set(new PermissionSnapshot(
                RoleBasedAuthorizer.grantsOf(Role.OWNER), Set.of(), Set.of(), scopes, false, List.of()));
        try {
            assertThrows(
                    AuthorizationException.class,
                    () -> new VerifyAuditChainUseCase(new RecordingAudit(chain(3)), 2, 100).verify(owner, TENANT));
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void aTenantSeesOnlyItsOwnChain() {
        List<AuditChainEntry> mixed = new ArrayList<>(chain(3));
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        mixed.addAll(chain(elsewhere, 3, 4));

        RecordingAudit audit = new RecordingAudit(mixed);
        VerifyAuditChainUseCase.AuditHealth health = new VerifyAuditChainUseCase(audit, 2, 1_000)
                .verify(new Principal("operator", elsewhere, Set.of(Role.OWNER)), elsewhere);

        assertEquals(4, health.events(), "the other tenant's rows are not part of this chain");
        assertTrue(health.intact());
    }

    private static List<AuditChainEntry> chain(int length) {
        return chain(TENANT, 0, length);
    }

    private static List<AuditChainEntry> chain(TenantId tenant, int seqOffset, int length) {
        List<AuditChainEntry> entries = new ArrayList<>();
        String previous = AuditChain.GENESIS;

        for (int i = 1; i <= length; i++) {
            long seq = seqOffset + i;
            AuditEvent event = AuditEvent.of(
                    tenant, "operator", "test.event", "target/" + seq, "detail " + seq, AT.plusSeconds(seq));
            String hash = AuditChain.hashOf(seq, event, previous);
            entries.add(new AuditChainEntry(seq, event, hash, previous));
            previous = hash;
        }
        return entries;
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditChainEntry> entries;

        RecordingAudit(List<AuditChainEntry> entries) {
            this.entries = List.copyOf(entries);
        }

        @Override
        public void append(AuditEvent event) {
            throw new UnsupportedOperationException("verification reads only");
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return entries.stream()
                    .filter(entry -> entry.event().tenant().equals(tenant) && entry.seq() > seq)
                    .sorted((a, b) -> Long.compare(a.seq(), b.seq()))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return entries.stream()
                    .filter(entry -> entry.event().tenant().equals(tenant) && entry.seq() < seq)
                    .sorted((a, b) -> Long.compare(b.seq(), a.seq()))
                    .limit(limit)
                    .toList();
        }
    }
}
