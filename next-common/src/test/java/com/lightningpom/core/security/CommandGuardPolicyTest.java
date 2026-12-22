package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The deny policy is a speed bump, not a boundary (P2#15). These cases keep it honest about what it does:
 * off by default, normalized matching that catches the trivial path/case dodge, and a reported reason.
 */
class CommandGuardPolicyTest {

    @Test
    void disabledByDefaultEverythingPasses() {
        assertTrue(
                CommandGuardPolicy.disabled().refusal(List.of("rm", "-rf", "/")).isEmpty());
    }

    @Test
    void matchesTheExecutableAndTheLiteralArguments() {
        CommandGuardPolicy policy = new CommandGuardPolicy(true, List.of("rm -rf", "mkfs"));
        assertEquals("rm -rf", policy.refusal(List.of("rm", "-rf", "/")).orElseThrow());
        assertEquals(
                "mkfs", policy.refusal(List.of("sh", "-c", "mkfs", "/dev/sda")).orElseThrow());
        assertTrue(policy.refusal(List.of("echo", "hello")).isEmpty());
    }

    @Test
    void normalizesPathAndCase() {
        CommandGuardPolicy policy = new CommandGuardPolicy(true, List.of("shutdown", "/bin/MKFS"));
        assertEquals("shutdown", policy.refusal(List.of("/sbin/SHUTDOWN")).orElseThrow());
        assertEquals("mkfs", policy.refusal(List.of("mkfs")).orElseThrow());
    }

    @Test
    void blankEntriesAreIgnored() {
        CommandGuardPolicy policy = new CommandGuardPolicy(true, List.of("", "  ", "dd"));
        assertEquals("dd", policy.refusal(List.of("dd")).orElseThrow());
    }
}
