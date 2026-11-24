package com.lightningpom.core.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * How two versions compare (M15-10).
 *
 * <p>The precheck refuses a package that is not newer than the running agent, so this comparison is the
 * gate every upgrade passes through. The earlier implementation read three numeric segments and threw on
 * anything else - which made a caller offering "1.2" get a 500, and made a misconfigured minimum version
 * break every precheck instead of the one that named it.
 */
class AgentVersionsTest {

    @Test
    void theNumericSegmentsDecide() {
        assertTrue(AgentVersions.compare("1.2.3", "1.2.4") < 0);
        assertTrue(AgentVersions.compare("1.2.4", "1.2.3") > 0);
        assertTrue(AgentVersions.compare("2.0.0", "1.99.99") > 0);
        assertEquals(0, AgentVersions.compare("1.2.3", "1.2.3"));
    }

    /**
     * The version this repository ships. The precheck used to read it as "older than 1.0.0" and refuse
     * every upgrade of this build outright.
     */
    @Test
    void aSnapshotIsAUsableVersion() {
        assertTrue(AgentVersions.compare("0.0.1-SNAPSHOT", "0.0.1") < 0, "a snapshot is before its release");
        assertTrue(AgentVersions.compare("0.0.1-SNAPSHOT", "1.0.0") < 0, "this build is older than 1.0.0");
        assertTrue(AgentVersions.compare("0.0.2-SNAPSHOT", "0.0.1-SNAPSHOT") > 0, "a newer snapshot is newer");
        assertEquals(0, AgentVersions.compare("0.0.1-SNAPSHOT", "0.0.1-SNAPSHOT"));
    }

    @Test
    void twoQualifiedBuildsAreNotTheSameVersion() {
        assertTrue(AgentVersions.compare("1.0.0-rc.1", "1.0.0-rc.2") < 0);
        assertTrue(AgentVersions.compare("1.0.0-SNAPSHOT", "1.0.0-rc.1") < 0);
        assertFalse(AgentVersions.compare("1.0.0-SNAPSHOT", "1.0.0") == 0, "a snapshot is not its release");
    }

    @Test
    void whatIsNotAVersionIsRefusedWithAReason() {
        for (String refused : new String[] {"1.2", "1.2.3.4", "x.y.z", "", "  ", "1.2.x", "1.2.3-"}) {
            assertFalse(AgentVersions.isValid(refused), "'" + refused + "' is not a version");
            IllegalArgumentException failure =
                    assertThrows(IllegalArgumentException.class, () -> AgentVersions.compare(refused, "1.0.0"));
            assertTrue(
                    failure.getMessage().contains("not a version"),
                    "the refusal names the problem: " + failure.getMessage());
        }
        assertFalse(AgentVersions.isValid(null));
    }

    @Test
    void aValidVersionIsAccepted() {
        assertTrue(AgentVersions.isValid("1.2.3"));
        assertTrue(AgentVersions.isValid("0.0.1-SNAPSHOT"));
        assertTrue(AgentVersions.isValid("10.20.30"));
    }
}
