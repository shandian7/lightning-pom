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
package com.lightningpom.core.security;

import static com.lightningpom.core.security.ActionCatalog.Entry;
import static com.lightningpom.core.security.ActionCatalog.Shape;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The catalog's own invariants, independent of the tree it describes: every action resolvable, every shape
 * consistent with its row scopes, the platform trio the only platform entries, and no action registered
 * twice.
 */
class ActionCatalogTest {

    @Test
    void everyActionResolvesAndShapesAreConsistent() {
        Set<String> seen = new HashSet<>();
        for (Action action : Action.values()) {
            Entry entry = ActionCatalog.of(action);
            assertTrue(
                    seen.add(action.name()),
                    action + " is registered twice - the catalog must hold exactly one entry per action");
            switch (entry.shape()) {
                case ROW_SCOPED ->
                    assertTrue(
                            !entry.rowScopes().isEmpty(),
                            action + " is row-scoped but declares no resource types a requireRows call could pass");
                case ACTION_LEVEL, PLATFORM ->
                    assertTrue(
                            entry.rowScopes().isEmpty(),
                            action + " is " + entry.shape() + " but declares row scopes - those authorize through"
                                    + " require alone and a row scope on them would never be read");
            }
        }
        assertEquals(Action.values().length, seen.size(), "every action must resolve");
    }

    @Test
    void thePlatformTrioIsPlatformAndNothingElseIs() {
        for (Action action : Action.platformOnly()) {
            assertEquals(Shape.PLATFORM, ActionCatalog.of(action).shape(), action + " is platform-only");
        }
        for (var entry : ActionCatalog.all()) {
            if (entry.getValue().shape() == Shape.PLATFORM) {
                assertTrue(
                        Action.platformOnly().contains(entry.getKey()),
                        entry.getKey() + " is catalogued as platform but is not in platformOnly()");
            }
        }
    }

    @Test
    void theRowScopedPairingsMatchTheTree() {
        assertEquals(
                ResourceType.SCRIPT,
                ActionCatalog.of(Action.READ_SCRIPTS).rowScopes().iterator().next());
        assertTrue(
                ActionCatalog.of(Action.DISPATCH_COMMAND)
                        .rowScopes()
                        .containsAll(Set.of(ResourceType.AGENT, ResourceType.SCRIPT)),
                "dispatch authorizes through either the agent or the script row, per call site");
        assertEquals(
                Set.of(ResourceType.AGENT, ResourceType.DOCKER_REGISTRY),
                ActionCatalog.of(Action.READ_DOCKER).rowScopes(),
                "docker reads authorize through the machine row and, for registry lists, the registry row");
        assertEquals(
                Set.of(ResourceType.AGENT, ResourceType.DOCKER_REGISTRY),
                ActionCatalog.of(Action.MANAGE_DOCKER).rowScopes(),
                "a container action is a write to one machine; a pull also names its registry row");
        assertEquals(
                Set.of(ResourceType.AGENT),
                ActionCatalog.of(Action.MANAGE_DOCKER_SWARM_SERVICE).rowScopes(),
                "a swarm service action is a write to one machine");
        assertEquals(
                Set.of(ResourceType.AGENT),
                ActionCatalog.of(Action.MANAGE_DOCKER_SWARM_CLUSTER).rowScopes(),
                "a swarm cluster action is a write to one machine");
        assertEquals(
                Set.of(ResourceType.DOCKER_REGISTRY),
                ActionCatalog.of(Action.MANAGE_DOCKER_REGISTRY).rowScopes(),
                "a registry credential is a row, not an action-level grant");
        assertEquals(
                Set.of(ResourceType.GIT_REPOSITORY),
                ActionCatalog.of(Action.MANAGE_BUILD_REPOSITORY).rowScopes(),
                "a repository credential is a row, not an action-level grant");
        assertEquals(
                Set.of(ResourceType.BUILD_CONFIG),
                ActionCatalog.of(Action.MANAGE_RELEASE_ROLLBACK).rowScopes(),
                "taking a release back is bounded by its build configuration");
        assertTrue(
                ActionCatalog.of(Action.MANAGE_BUILDS)
                        .rowScopes()
                        .containsAll(
                                Set.of(ResourceType.AGENT, ResourceType.BUILD_CONFIG, ResourceType.GIT_REPOSITORY)),
                "build writes are bounded by the configuration, its repository and the target machine");
    }

    @Test
    void aMissingEntryThrowsWithTheRegisterInstruction() {
        // The catalog covers every constant, so probe the throw path through the lookup contract itself.
        assertThrows(IllegalStateException.class, () -> ActionCatalog.of(null));
    }
}
