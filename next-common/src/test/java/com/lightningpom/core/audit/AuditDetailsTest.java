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
package com.lightningpom.core.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The detail whitelist is the chain reader's contract: a key an operator can filter by, never a sentence.
 * Only the <em>first</em> key is vocabulary; everything after its {@code =} is a value, and a value may
 * itself contain an {@code =} (a path like {@code /srv/app=1.conf}, an argv like {@code echo --color=auto}).
 * Scanning the whole string for {@code key=} shapes used to throw <em>after</em> the operation had already
 * run, leaving an unaudited success and a push ledger row stuck IN_FLIGHT.
 */
class AuditDetailsTest {

    @Test
    void pairsKeepTheOrderTheCallerWrote() {
        assertEquals(
                "path=/a.txt outcome=ok bytes=6 mode=0644",
                AuditDetails.of("path", "/a.txt", "outcome", "ok", "bytes", 6, "mode", "0644"));
    }

    @Test
    void anInventedKeyIsRefusedInsteadOfBecomingVocabulary() {
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class, () -> AuditDetails.of("path", "/a.txt", "surprise", "value"));
        assertTrue(refused.getMessage().contains("surprise"), refused.getMessage());
        assertTrue(refused.getMessage().contains("whitelist"), refused.getMessage());
    }

    @Test
    void aFreeTextDetailIsRefusedEvenWhenItCarriesOneKnownKey() {
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked("the password was changed"));
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked("please note path=/a.txt"));
        assertEquals(
                "outcome=reconciled sizeBytes=6 sha256=abc",
                AuditDetails.checked("outcome=reconciled sizeBytes=6 sha256=abc"));
    }

    @Test
    void aFreeTextSentenceCannotBeSmuggledInBehindAKey() {
        // The first key=value must be at offset zero: "reason=" appearing later is still a sentence.
        assertThrows(
                IllegalArgumentException.class, () -> AuditDetails.checked("the operator said reason=it was late"));
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked("please note color=auto"));
    }

    @Test
    void anUnknownFirstKeyIsRefusedButAValueIsNeverScanned() {
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked("surprise=value outcome=ok"));
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked(""));
    }

    @Test
    void operatorTextCannotBeTheWholeDetailEvenBehindAWhitelistedKey() {
        // reason= is a value carrier beside a structural key, never the whole detail.
        assertThrows(IllegalArgumentException.class, () -> AuditDetails.checked("reason=operator typed this sentence"));
        assertEquals(
                "outcome=failed reason=operator typed this sentence",
                AuditDetails.checked("outcome=failed reason=operator typed this sentence"));
    }

    @Test
    void anEqualsSignInsideAValueIsNotReadAsAnotherKey() {
        assertEquals(
                "path=/srv/app=1.conf outcome=ok mode=0644",
                AuditDetails.checked("path=/srv/app=1.conf outcome=ok mode=0644"));
        assertEquals(
                "commandId=c1 exit=0 stdoutBytes=0 stderrBytes=0 truncated=false timedOut=false"
                        + " argv=[sh, -c, echo --color=auto]",
                AuditDetails.checked("commandId=c1 exit=0 stdoutBytes=0 stderrBytes=0 truncated=false"
                        + " timedOut=false argv=[sh, -c, echo --color=auto]"));
    }

    @Test
    void everyDetailStopsAtTheColumnCeiling() {
        String longPath = "/" + "a".repeat(AuditEvent.MAX_DETAIL_CHARS);
        String detail = AuditDetails.of("path", longPath, "outcome", "ok");
        assertEquals(AuditEvent.MAX_DETAIL_CHARS, detail.length());
        assertTrue(detail.startsWith("path=/"), detail.substring(0, 32));
    }
}
