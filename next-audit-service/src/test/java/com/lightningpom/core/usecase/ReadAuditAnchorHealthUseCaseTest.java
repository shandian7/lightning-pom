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
package com.lightningpom.core.usecase;

import static com.lightningpom.core.observation.AuditAnchorVerdictStore.Kind;
import static com.lightningpom.core.observation.AuditAnchorVerdictStore.Verdict;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.observation.AuditAnchorVerdictStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * What the health endpoint says about the anchor, and how sure of it it is.
 *
 * <p>The cases that matter are the ones a naive reading gets wrong: a deployment with no witnesses, a tenant
 * nobody has compared yet, and a comparison old enough that it no longer says anything about now.
 */
class ReadAuditAnchorHealthUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    private static final long STALE_AFTER = 60_000;

    private static Principal operator() {
        return new Principal("11111111-1111-1111-1111-111111111111", TENANT, Set.of(Role.OWNER));
    }

    private static ReadAuditAnchorHealthUseCase reader(AuditAnchorVerdictStore store) {
        return new ReadAuditAnchorHealthUseCase(store, Clock.fixed(NOW, ZoneOffset.UTC), STALE_AFTER);
    }

    @Test
    void aTenantNobodyComparedYetIsNotAnIntactTrail() {
        ReadAuditAnchorHealthUseCase.AnchorHealth health =
                reader(new AuditAnchorVerdictStore()).read(operator(), TENANT);

        assertEquals(Kind.UNCOMPARED, health.kind());
        assertNull(health.observedAtEpochMillis());
        assertNull(health.ageMillis());
        assertFalse(health.stale());
        assertTrue(health.problem().contains("no anchor comparison"), health.problem());
    }

    @Test
    void aComparisonThatAgreesIsIntact() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        store.recordVerdict(TENANT, new Verdict(Kind.INTACT, 10, 12, NOW.minusSeconds(5), null));

        ReadAuditAnchorHealthUseCase.AnchorHealth health = reader(store).read(operator(), TENANT);

        assertEquals(Kind.INTACT, health.kind());
        assertEquals(10, health.anchoredSeq());
        assertEquals(12, health.headSeq());
        assertFalse(health.stale());
        assertNull(health.problem());
        assertEquals(5_000L, health.ageMillis());
    }

    @Test
    void aComparisonThatDisagreesIsContradicted() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        store.recordVerdict(
                TENANT, new Verdict(Kind.CONTRADICTED, 10, 12, NOW.minusSeconds(5), "the tail was rewritten"));

        ReadAuditAnchorHealthUseCase.AnchorHealth health = reader(store).read(operator(), TENANT);

        assertEquals(Kind.CONTRADICTED, health.kind());
        assertEquals("the tail was rewritten", health.problem());
    }

    @Test
    void anOldComparisonIsStaleRatherThanCurrent() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        store.recordVerdict(TENANT, new Verdict(Kind.INTACT, 10, 12, NOW.minusSeconds(3600), null));

        ReadAuditAnchorHealthUseCase.AnchorHealth health = reader(store).read(operator(), TENANT);

        assertEquals(
                Kind.INTACT, health.kind(), "the verdict says what it found; the age says whether it still counts");
        assertTrue(health.stale());
        assertEquals(3_600_000L, health.ageMillis());
        assertTrue(health.problem().contains("old"), health.problem());
    }

    @Test
    void aTenantWithNoAnchorIsUnanchoredRatherThanContradicted() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        store.recordVerdict(
                TENANT,
                AuditAnchorVerdictStore.Verdict.of(new AuditAnchorKeeper.AnchorVerdict(TENANT, 0, 0, null), NOW));

        ReadAuditAnchorHealthUseCase.AnchorHealth health = reader(store).read(operator(), TENANT);

        assertEquals(Kind.UNANCHORED, health.kind());
        assertFalse(health.stale());
    }

    @Test
    void aNewerComparisonReplacesTheOlderOne() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        store.recordVerdict(TENANT, new Verdict(Kind.CONTRADICTED, 10, 12, NOW.minusSeconds(60), "old news"));
        store.recordVerdict(TENANT, new Verdict(Kind.INTACT, 20, 22, NOW.minusSeconds(5), null));

        ReadAuditAnchorHealthUseCase.AnchorHealth health = reader(store).read(operator(), TENANT);

        assertEquals(Kind.INTACT, health.kind(), "the newest answer is the answer");
        assertEquals(20, health.anchoredSeq());
    }

    @Test
    void theVerdictKindsAreNotOneBoolean() {
        assertEquals(
                5, Kind.values().length, "intact, contradicted, unanchored, disabled and uncomparared are five facts");
        assertEquals("intact", Kind.INTACT.tag());
        assertEquals("contradicted", Kind.CONTRADICTED.tag());
    }
}
