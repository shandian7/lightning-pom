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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Role;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The port's own fallbacks for the two batch reads: an adapter that overrides nothing still answers the batch
 * question correctly, by walking the single-row read it already implements.
 *
 * <p>This is the half the JDBC adapter's statement cannot prove. A fake that overrides the batch methods hides
 * the default body entirely, so the delivery's answer to "can every implementation serve this shape" would be
 * an untested claim about the interface - the shape named for a port method nobody ran.
 */
class UserStoreBatchDefaultsTest {

    private static final TenantId HOME = TenantId.STANDALONE;

    @Test
    void theDefaultReadsWalkTheSingleRowReadsAndKeepTheirAbsenceRules() {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        UUID bob = users.add("bob", "hash");
        UUID absent = UUID.randomUUID();
        users.grant(alice, HOME, Set.of(Role.OWNER));
        users.grant(bob, elsewhere, Set.of(Role.OPERATOR));

        Map<UUID, UserAccount> accounts = users.findByIds(List.of(alice, bob, absent));
        assertEquals(
                Set.of(alice, bob),
                accounts.keySet(),
                "an id with no account row is absent from the answer rather than an error");
        assertEquals("alice", accounts.get(alice).loginName());

        assertEquals(
                Set.of(alice),
                users.membersAmong(HOME, List.of(alice, bob, absent)),
                "membership is the named tenant's: bob's role is elsewhere and the absent id is nobody");
        assertEquals(
                Set.of(bob),
                users.membersAmong(elsewhere, List.of(alice, bob)),
                "and the same batch question in the other tenant answers with that tenant's member");
        assertTrue(users.findByIds(List.of()).isEmpty(), "nobody asked about is an empty answer");
        assertTrue(users.membersAmong(HOME, List.of()).isEmpty());

        assertThrows(NullPointerException.class, () -> users.findByIds(null));
        assertThrows(NullPointerException.class, () -> users.membersAmong(HOME, null));
    }
}
