package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProtocolContractTest {

    @Test
    void shellMetacharactersStayLiteralArguments() {
        CommandDispatch dispatch =
                new CommandDispatch("c1", List.of("sh", "-c", "true; rm -rf /"), "/tmp", 5_000, Map.of());

        assertEquals(3, dispatch.argv().size());
        assertEquals("true; rm -rf /", dispatch.argv().get(2));
    }

    @Test
    void argvIsImmutable() {
        CommandDispatch dispatch = new CommandDispatch("c1", List.of("echo", "hi"), null, 1_000, Map.of());
        assertThrows(UnsupportedOperationException.class, () -> dispatch.argv().add("boom"));
    }

    @Test
    void rejectsUnusableCommands() {
        assertThrows(
                IllegalArgumentException.class, () -> new CommandDispatch("c1", List.of(), "/tmp", 1_000, Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandDispatch("c1", List.of("ls", "a\0b"), "/tmp", 1_000, Map.of()));
        assertThrows(
                IllegalArgumentException.class, () -> new CommandDispatch(" ", List.of("ls"), "/tmp", 1_000, Map.of()));
        assertThrows(
                IllegalArgumentException.class, () -> new CommandDispatch("c1", List.of("ls"), "/tmp", 0, Map.of()));
    }

    @Test
    void environmentIsCopiedDefensively() {
        CommandDispatch dispatch = new CommandDispatch("c1", List.of("ls"), "/tmp", 1_000, Map.of("A", "B"));
        assertEquals(Map.of("A", "B"), dispatch.environment());
    }

    @Test
    void versionCompatibilityIsMajorScoped() {
        assertTrue(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(1, 4)));
        assertTrue(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(1, 0)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(2, 0)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(0, 9)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(null));
    }

    @Test
    void messageCodesRoundTripAndRejectUnknown() {
        for (MsgType type : MsgType.values()) {
            assertEquals(type, MsgType.fromCode(type.code()));
        }
        assertThrows(IllegalArgumentException.class, () -> MsgType.fromCode(99));
    }
}
