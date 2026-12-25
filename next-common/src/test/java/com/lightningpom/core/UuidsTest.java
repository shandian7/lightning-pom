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
package com.lightningpom.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * One refusal sentence for every id a request carries, and the same parse under each concept's name.
 *
 * <p>The cases that matter are the two the old JDK call did not answer like a request mistake: a text that is not
 * a UUID (it quoted the caller's value and named no concept) and a missing or blank one (it raised a
 * {@link NullPointerException}, which is a 500 for something the caller can fix).
 */
class UuidsTest {

    private static final String VALUE = "00000000-0000-0000-0000-0000000000a1";

    @Test
    void everyConceptIsParsedIntoItsUuid() {
        UUID expected = UUID.fromString(VALUE);

        assertEquals(expected, Uuids.tenant(VALUE));
        assertEquals(expected, Uuids.agent(VALUE));
        assertEquals(expected, Uuids.user(VALUE));
        assertEquals(expected, Uuids.invitation(VALUE));
        assertEquals(expected, Uuids.registry(VALUE));
        assertEquals(expected, Uuids.pull(VALUE));
    }

    @Test
    void eachConceptNamesItselfWhenTheTextIsNotAUuid() {
        assertRefused("a tenant id has to be a UUID", () -> Uuids.tenant("not-a-uuid"));
        assertRefused("an agent id has to be a UUID", () -> Uuids.agent("not-a-uuid"));
        assertRefused("a user id has to be a UUID", () -> Uuids.user("not-a-uuid"));
        assertRefused("an invitation id has to be a UUID", () -> Uuids.invitation("not-a-uuid"));
        assertRefused("a registry id has to be a UUID", () -> Uuids.registry("not-a-uuid"));
        assertRefused("a pull id has to be a UUID", () -> Uuids.pull("not-a-uuid"));
    }

    @Test
    void theSentenceNeverQuotesTheCallerText() {
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> Uuids.user("sensitive-caller-text"));

        assertEquals("a user id has to be a UUID", refused.getMessage());
    }

    @Test
    void aMissingOrBlankIdIsMalformedRatherThanACrash() {
        assertRefused("a user id has to be a UUID", () -> Uuids.user(null));
        assertRefused("a user id has to be a UUID", () -> Uuids.user(""));
        assertRefused("a user id has to be a UUID", () -> Uuids.user("   "));
    }

    @Test
    void tenantAndAgentParseSpeakTheSameSentenceThroughTheSharedHelper() {
        assertRefused("a tenant id has to be a UUID", () -> TenantId.parse("not-a-uuid"));
        assertRefused("an agent id has to be a UUID", () -> AgentId.parse("not-a-uuid"));

        assertEquals(TenantId.parse(VALUE), new TenantId(UUID.fromString(VALUE)));
        assertEquals(AgentId.parse(VALUE), new AgentId(UUID.fromString(VALUE)));
    }

    private static void assertRefused(String expected, Executable call) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, call, expected);
        assertEquals(expected, refused.getMessage());
    }
}
