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
package com.lightningpom.core.observation;

import static com.lightningpom.core.audit.AuditAnchorKeeper.AnchorVerdict;
import static com.lightningpom.core.observation.AuditAnchorVerdictStore.Kind;
import static com.lightningpom.core.observation.AuditAnchorVerdictStore.Verdict;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Where the newest anchor comparison waits until somebody asks.
 *
 * <p>The order of the two questions is the whole mechanism: a keeper verdict with no anchor carries a problem
 * text of its own, so asking "is it intact" first would call a tenant with no history INTACT. The store answers
 * "unanchored" first, and that is the assertion the class exists to protect.
 */
class AuditAnchorVerdictStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static Verdict of(long anchoredSeq, long headSeq, String problem) {
        return Verdict.of(new AnchorVerdict(TenantId.STANDALONE, anchoredSeq, headSeq, problem), NOW);
    }

    @Test
    void anAbsentWitnessIsUnanchoredEvenWhenTheKeeperCarriesAProblem() {
        assertEquals(Kind.UNANCHORED, of(0, 4, "no anchor").kind());
        assertEquals(Kind.INTACT, of(4, 4, null).kind());
        assertEquals(Kind.CONTRADICTED, of(4, 5, "head moved").kind());
    }

    @Test
    void everyKindTravelsUnderItsOwnLowercaseTag() {
        for (Kind kind : Kind.values()) {
            assertEquals(kind.name().toLowerCase(java.util.Locale.ROOT), kind.tag());
        }
    }

    @Test
    void aVerdictSaysWhatItFoundAndWhenAndNeverANegativeSequence() {
        assertThrows(IllegalArgumentException.class, () -> new Verdict(null, 1, 1, NOW, null));
        assertThrows(IllegalArgumentException.class, () -> new Verdict(Kind.INTACT, -1, 1, NOW, null));
        assertThrows(IllegalArgumentException.class, () -> new Verdict(Kind.INTACT, 1, -1, NOW, null));
        assertThrows(IllegalArgumentException.class, () -> new Verdict(Kind.INTACT, 1, 1, null, null));
    }

    @Test
    void recordsReplaceTheOlderAnswerAndTheNewestObservationIsTheLatestOne() {
        AuditAnchorVerdictStore store = new AuditAnchorVerdictStore();
        assertTrue(store.latestVerdict(TenantId.STANDALONE).isEmpty());
        assertTrue(store.newestObservation().isEmpty());

        Verdict first = of(4, 4, null);
        store.recordVerdict(TenantId.STANDALONE, first);
        assertEquals(first, store.latestVerdict(TenantId.STANDALONE).orElseThrow());
        assertEquals(NOW, store.newestObservation().orElseThrow());

        Instant later = NOW.plusSeconds(60);
        Verdict second = Verdict.of(new AnchorVerdict(TenantId.STANDALONE, 5, 5, null), later);
        store.recordVerdict(TenantId.STANDALONE, second);
        assertEquals(second, store.latestVerdict(TenantId.STANDALONE).orElseThrow());

        // An older answer filed after a newer one must not move the instant backwards.
        store.recordVerdict(TenantId.STANDALONE, first);
        assertEquals(later, store.newestObservation().orElseThrow());
        assertEquals(first, store.latestVerdict(TenantId.STANDALONE).orElseThrow());
    }
}
