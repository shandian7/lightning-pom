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
package com.lightningpom.identity.core.identity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The login-name rule that keeps the chain's two id spaces disjoint: a name whose shape is a canonical account id
 * would live in both - {@code user/<account id>} and {@code user/<login name>} - and a read matching the bare
 * string across both would let one account be read as the other. Refused at the naming boundary,
 * not
 * by a reader's discipline.
 */
class AccountPolicyTest {

    @Test
    void aLoginNameShapedLikeACanonicalAccountIdIsRefused() {
        assertFalse(
                AccountPolicy.validLoginName(UUID.randomUUID().toString()),
                "a canonical UUID is exactly the collision the rule exists for");
        assertFalse(
                AccountPolicy.validLoginName("550e8400-e29b-41d4-a716-446655440000"),
                "a fixed canonical shape, not just whatever this run generated");
    }

    @Test
    void shortGroupHexFormsParseButAreNotIdShapesSoTheyPass() {
        // UUID.fromString pads these (1-2-3-4-5 -> 00000001-0002-0003-0004-000000000005), but no id is ever
        // written in anything but the canonical 36-character shape, so refusing them would over-reject.
        assertTrue(AccountPolicy.validLoginName("1-2-3-4-5"));
        assertTrue(AccountPolicy.validLoginName("a-1-1-1-1"));
    }

    @Test
    void digitsAndSeparatorsThatAreNotAUuidStillPass() {
        assertTrue(AccountPolicy.validLoginName("t137admin"));
        assertTrue(AccountPolicy.validLoginName("0-some-name"));
        assertTrue(
                AccountPolicy.validLoginName("3.14_is_fine"),
                "the refusal is the canonical round-trip, not anything with a hyphen in it");
    }

    @Test
    void anUppercaseCanonicalShapeIsNotAShapeThisSystemWrites() {
        // UUID.fromString("550E8400-…").toString() comes back lowercase, so the round-trip passes this name -
        // deliberate: ids are only ever written lowercase (UUID.toString()) and the target match is a
        // case-sensitive String.equals, so an uppercase login name can never collide with an id address.
        assertTrue(
                AccountPolicy.validLoginName("550E8400-E29B-41D4-A716-446655440000"),
                "uppercase is a canonical reading, not a canonical writing; the shape is allowed and stated here");
    }

    @Test
    void theRefusalSentenceNamesTheIdRule() {
        String rules = AccountPolicy.loginNameRules();
        assertTrue(
                rules.contains("cannot look like an account id"),
                "the sentence an operator reads must carry the rule that refused them: " + rules);
    }
}
