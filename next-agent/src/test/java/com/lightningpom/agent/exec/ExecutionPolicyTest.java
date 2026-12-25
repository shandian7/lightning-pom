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
package com.lightningpom.agent.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * What this machine is willing to run, and where.
 *
 * <p>The cases below are the boundary the old command path did not have: a caller could name any directory
 * and any environment it liked, and the argument vector - the one thing the platform did control - was
 * therefore not the whole of what ran.
 */
class ExecutionPolicyTest {

    @Test
    void theBaselineIsBuiltRatherThanInherited() {
        ExecutionEnvironment environment =
                ExecutionEnvironment.baseline(Map.of("PATH", "/usr/bin", "LIGHTNINGPOM_ENROLLMENT_CODE", "secret"));

        assertEquals("/usr/bin", environment.baselineEnvironment().get("PATH"));
        assertFalse(
                environment.baselineEnvironment().containsKey("LIGHTNINGPOM_ENROLLMENT_CODE"),
                "the baseline is the list this class wrote down, so a deployment secret is not in it");
    }

    @Test
    void aLoaderHookIsRefused() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        CommandRefusedException refused = assertThrows(
                CommandRefusedException.class, () -> environment.apply(Map.of("LD_PRELOAD", "/tmp/evil.so")));

        assertEquals("EXEC_ENV_FORBIDDEN", refused.code());
        assertEquals("LD_PRELOAD", refused.field());
    }

    @Test
    void aShellStartupHookIsRefused() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        assertThrows(CommandRefusedException.class, () -> environment.apply(Map.of("BASH_ENV", "/tmp/rc")));
    }

    @Test
    void thePlatformNamespaceIsRefused() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        CommandRefusedException refused = assertThrows(
                CommandRefusedException.class, () -> environment.apply(Map.of("LIGHTNINGPOM_MFA_KEY", "x")));

        assertEquals("EXEC_ENV_RESERVED", refused.code());
    }

    @Test
    void aNameThatIsNotAPlainIdentifierIsRefused() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        assertThrows(CommandRefusedException.class, () -> environment.apply(Map.of("not a name", "x")));
    }

    @Test
    void anOrdinaryNameIsAllowed() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        Map<String, String> applied = environment.apply(Map.of("DEPLOY_ENV", "staging"));

        assertEquals("staging", applied.get("DEPLOY_ENV"));
    }

    @Test
    void theShadowModeDropsWhatItWouldRefuseInsteadOfBreakingTheCommand() {
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();

        ExecutionEnvironment.Result result = environment.apply(Map.of("LD_PRELOAD", "/tmp/evil.so"), false);

        assertFalse(result.environment().containsKey("LD_PRELOAD"));
        assertEquals(java.util.List.of("LD_PRELOAD"), result.dropped());
    }

    @Test
    void theEnvironmentDigestChangesWhenAValueChanges() {
        String first = ExecutionEnvironment.digest(Map.of("A", "1"));
        String second = ExecutionEnvironment.digest(Map.of("A", "2"));
        String same = ExecutionEnvironment.digest(Map.of("A", "1"));

        assertFalse(first.equals(second));
        assertEquals(first, same);
    }

    @Test
    void aWorkingDirectoryOutsideEveryRootIsRefused() {
        ExecutionPolicy policy = ExecutionPolicy.enforcing(ExecRoots.disabled(), ExecutionEnvironment.baseline());

        CommandRefusedException refused =
                assertThrows(CommandRefusedException.class, () -> policy.resolveWorkingDirectory("/etc"));

        assertEquals("EXEC_PATH_ESCAPE", refused.code());
    }

    @Test
    void aWorkingDirectoryInsideARootIsAccepted() throws Exception {
        Path root = Files.createTempDirectory("exec-root");
        Path inside = Files.createDirectory(root.resolve("work"));
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + root), ExecutionEnvironment.baseline());

        assertEquals(inside.toRealPath(), policy.resolveWorkingDirectory(inside.toString()));
    }

    @Test
    void aWorkingDirectoryThatClimbsOutOfItsRootIsRefused() throws Exception {
        Path root = Files.createTempDirectory("exec-root");
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + root), ExecutionEnvironment.baseline());

        CommandRefusedException refused = assertThrows(
                CommandRefusedException.class,
                () -> policy.resolveWorkingDirectory(root.resolve("..").toString()));

        assertEquals("EXEC_PATH_ESCAPE", refused.code());
    }

    @Test
    void aWorkingDirectoryThroughASymbolicLinkIsRefused() throws Exception {
        Path root = Files.createTempDirectory("exec-root");
        Path target = Files.createTempDirectory("exec-target");
        Path link = root.resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | java.io.IOException noLinks) {
            return; // a filesystem without symbolic links cannot show this shape
        }
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + root), ExecutionEnvironment.baseline());

        CommandRefusedException refused =
                assertThrows(CommandRefusedException.class, () -> policy.resolveWorkingDirectory(link.toString()));

        assertEquals("EXEC_PATH_SYMLINK", refused.code());
    }

    /** An absolute path that exists on every platform this suite runs on; "/srv/build" is not one on Windows. */
    private static final String EXEC_ROOT = Path.of(System.getProperty("java.io.tmpdir"))
            .toAbsolutePath()
            .resolve("lp-exec-root")
            .toString();

    @Test
    void anUnknownRootIsRefused() {
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + EXEC_ROOT), ExecutionEnvironment.baseline());

        CommandRefusedException refused =
                assertThrows(CommandRefusedException.class, () -> policy.resolveRooted("nope", "."));

        assertEquals("EXEC_ROOT_UNKNOWN", refused.code());
    }

    @Test
    void theShadowModeRecordsWhatItWouldRefuseAndStillRuns() {
        ExecutionPolicy policy = ExecutionPolicy.shadowing(
                ExecRoots.disabled(),
                ExecutionEnvironment.baseline(),
                Instant.now().plus(1, ChronoUnit.DAYS));

        ExecutionPolicy.Decision decision = policy.decide("/etc", Map.of("LD_PRELOAD", "/tmp/evil.so"));

        assertTrue(decision.wouldRefuse());
        assertEquals("EXEC_PATH_ESCAPE", decision.refusalCode());
        assertEquals(Path.of("/etc"), decision.directory(), "shadow runs the command the way it used to run");
        assertFalse(decision.environment().containsKey("LD_PRELOAD"), "the environment is narrowed even in shadow");
    }

    @Test
    void theEnforcingModeRefusesRatherThanRecords() {
        ExecutionPolicy policy = ExecutionPolicy.enforcing(ExecRoots.disabled(), ExecutionEnvironment.baseline());

        CommandRefusedException refused =
                assertThrows(CommandRefusedException.class, () -> policy.decide("/etc", Map.of()));

        assertEquals("EXEC_PATH_ESCAPE", refused.code());
    }

    @Test
    void aShadowPolicyNeedsADeadline() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ExecutionPolicy.shadowing(ExecRoots.disabled(), ExecutionEnvironment.baseline(), null));
    }

    @Test
    void anAbsentWorkingDirectoryMeansTheAgentsOwn() {
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + EXEC_ROOT), ExecutionEnvironment.baseline());

        assertNull(policy.decide(null, Map.of()).directory());
        assertNull(policy.decide("  ", Map.of()).directory());
    }

    @Test
    void anUnknownRootIsRefusedBeforeAnythingIsSpawned() {
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + EXEC_ROOT), ExecutionEnvironment.baseline());

        CommandRefusedException refused = assertThrows(
                CommandRefusedException.class,
                () -> policy.decide(null, "missing", ".", Map.of(), java.util.List.of(), "exec-policy/1"));

        assertEquals("EXEC_ROOT_UNKNOWN", refused.code());
        assertEquals("rootId", refused.field());
    }

    @Test
    void aV2DecisionCarriesTheProofFields() throws java.io.IOException {
        Path root = Files.createTempDirectory("lp-exec-root");
        try {
            ExecutionPolicy policy =
                    ExecutionPolicy.enforcing(ExecRoots.parse("work=" + root), ExecutionEnvironment.baseline());
            ExecutionPolicy.Decision decision =
                    policy.decide(null, "work", ".", Map.of("BUILD_ID", "42"), java.util.List.of(), "exec-policy/7");

            assertFalse(decision.wouldRefuse());
            assertEquals("work", decision.cwdRootId());
            assertEquals(".", decision.cwdRelative());
            assertEquals("exec-policy/7", decision.policyId());
            assertEquals("42", decision.environment().get("BUILD_ID"));
        } finally {
            // Best effort: the sandbox may refuse the unlink; the test's assertions do not depend on it.
            try {
                Files.deleteIfExists(root);
            } catch (java.io.IOException ignored) {
                // environment limitation, not a defect
            }
        }
    }

    @Test
    void aWorldWritablePrependIsRefused() throws java.io.IOException {
        Path loose = Files.createTempDirectory("lp-loose-bin");
        try {
            Assumptions.assumeTrue(
                    Files.getFileAttributeView(loose, PosixFileAttributeView.class) != null,
                    "a world-writable directory is a POSIX shape; this filesystem has no POSIX permissions");
            Files.setPosixFilePermissions(loose, java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"));
            ExecutionPolicy policy = ExecutionPolicy.enforcing(ExecRoots.disabled(), ExecutionEnvironment.baseline());
            CommandRefusedException refused = assertThrows(
                    CommandRefusedException.class,
                    () -> policy.decide(null, null, null, Map.of(), java.util.List.of(loose.toString()), null));
            assertEquals("EXEC_ENV_INVALID", refused.code());
            assertEquals("pathPrepend", refused.field());
        } finally {
            try {
                Files.deleteIfExists(loose);
            } catch (java.io.IOException ignored) {
                // environment limitation, not a defect
            }
        }
    }
}
