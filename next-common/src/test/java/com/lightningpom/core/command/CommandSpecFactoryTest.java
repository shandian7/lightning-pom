package com.lightningpom.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The environment entitlement: a caller who may dispatch but not choose the environment still gets the command
 * run, with the overlay dropped and the fact recorded. The agent checks the remaining names again, harder.
 *
 * <p>Every command here is addressed to a root id or to none. The absolute working directory that used to be a
 * parameter of this factory is gone with the frame that carried it - see {@code CommandSpecFactory} on why two
 * ways to name a directory were one too many.
 */
class CommandSpecFactoryTest {

    private static final TenantId HOME = TenantId.STANDALONE;

    @Test
    void aCallerWithoutTheActionLosesTheOverlayAndTheFactIsVisible() {
        CommandSpecFactory.Prepared prepared = CommandSpecFactory.build(
                principal(Set.of(Role.OBSERVER)),
                List.of("uptime"),
                "build",
                ".",
                Map.of("BUILD_ID", "7"),
                List.of(),
                1_000,
                HOME);

        assertTrue(prepared.environmentDropped());
        assertEquals(Map.of(), prepared.spec().environment());
        assertEquals(List.of(), prepared.spec().pathPrepend());
    }

    @Test
    void anOperatorKeepsTheOverlay() {
        CommandSpecFactory.Prepared prepared = CommandSpecFactory.build(
                principal(Set.of(Role.OPERATOR)),
                List.of("uptime"),
                "build",
                ".",
                Map.of("BUILD_ID", "7"),
                List.of(),
                1_000,
                HOME);

        assertFalse(prepared.environmentDropped());
        assertEquals(Map.of("BUILD_ID", "7"), prepared.spec().environment());
    }

    @Test
    void aRootedRequestWithoutTheActionAlsoLosesThePathPrepend() {
        CommandSpecFactory.Prepared prepared = CommandSpecFactory.build(
                principal(Set.of(Role.OBSERVER)),
                List.of("uptime"),
                "build",
                ".",
                Map.of("BUILD_ID", "7"),
                List.of("/opt/tools"),
                1_000,
                HOME);

        assertTrue(prepared.environmentDropped());
        assertEquals(Map.of(), prepared.spec().environment());
        assertEquals(List.of(), prepared.spec().pathPrepend());
        assertEquals("build", prepared.spec().rootId());
        assertEquals(".", prepared.spec().relativePath());
    }

    /**
     * A request that names no root stays root-less all the way to the machine, which then falls back to its own
     * working directory. Passing an empty string instead would turn a documented absence into a root nobody
     * declared.
     */
    @Test
    void aRequestWithNoDirectoryStaysRootlessRatherThanBecomingAnEmptyRoot() {
        CommandSpecFactory.Prepared prepared = CommandSpecFactory.build(
                principal(Set.of(Role.OPERATOR)), List.of("uptime"), null, null, Map.of(), List.of(), 1_000, HOME);

        assertNull(prepared.spec().rootId());
        assertNull(prepared.spec().relativePath());
        assertFalse(prepared.environmentDropped());
    }

    private static Principal principal(Set<Role> roles) {
        return new Principal("operator-1", HOME, roles);
    }
}
