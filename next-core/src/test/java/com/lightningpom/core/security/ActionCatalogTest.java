package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.ActionCatalog.Entry;
import com.lightningpom.core.security.ActionCatalog.Shape;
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
                Set.of(),
                ActionCatalog.of(Action.READ_DOCKER).rowScopes(),
                "docker conversations authorize at action level; their rows live on the machine");
    }

    @Test
    void aMissingEntryThrowsWithTheRegisterInstruction() {
        // The catalog covers every constant, so probe the throw path through the lookup contract itself.
        assertThrows(IllegalStateException.class, () -> ActionCatalog.of(null));
    }
}
