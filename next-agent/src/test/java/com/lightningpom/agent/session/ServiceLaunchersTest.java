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
package com.lightningpom.agent.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ServiceLaunchersTest {

    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String AGENT = UUID.randomUUID().toString();

    @Test
    void tokenizeGroupsQuotedSpansIntoSingleArguments() {
        assertEquals(
                List.of("-Dx=a b", "-jar", "foo.jar", "c d"),
                ServiceLaunchers.tokenize("-Dx=\"a b\" -jar foo.jar 'c d'"));
        assertEquals(List.of(""), ServiceLaunchers.tokenize("\"\""));
        assertEquals(List.of(), ServiceLaunchers.tokenize("   "));
        assertEquals(List.of(), ServiceLaunchers.tokenize(null));
    }

    @Test
    void tokenizeRefusesAnUnclosedQuote() {
        assertThrows(IllegalArgumentException.class, () -> ServiceLaunchers.tokenize("-Dx=\"abc"));
        assertThrows(IllegalArgumentException.class, () -> ServiceLaunchers.tokenize("it's"));
    }

    /**
     * The bypass this closes: before the policy was wired into the service channel, {@code /etc} went straight
     * into {@code builder.directory(...)} and a service definition could start a process there. Enforce mode
     * must refuse it before anything is spawned - not log, not fall back.
     */
    @Test
    void anEnforcingPolicyRefusesAServiceDirectoryOutsideTheRoots() throws java.io.IOException {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("lp-svc-root");
        try {
            ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                    SERVICE,
                    AGENT,
                    "svc",
                    ServiceRunMode.FILE,
                    null,
                    null,
                    null,
                    "true",
                    null,
                    "/etc",
                    Map.of(),
                    ServiceRestartPolicy.NEVER,
                    false,
                    1024,
                    1,
                    1);
            com.lightningpom.agent.exec.ExecutionPolicy policy = com.lightningpom.agent.exec.ExecutionPolicy.enforcing(
                    com.lightningpom.agent.exec.ExecRoots.parse("work=" + root),
                    com.lightningpom.agent.exec.ExecutionEnvironment.baseline());

            com.lightningpom.agent.exec.CommandRefusedException refused = assertThrows(
                    com.lightningpom.agent.exec.CommandRefusedException.class,
                    () -> ServiceLaunchers.start(definition, policy));

            assertEquals("EXEC_PATH_ESCAPE", refused.code());
            assertEquals("workingDirectory", refused.field());
        } finally {
            try {
                java.nio.file.Files.deleteIfExists(root);
            } catch (java.io.IOException ignored) {
                // the sandbox may refuse the unlink; the assertions do not depend on it
            }
        }
    }

    /**
     * The launcher's directory is the decision's directory, not the definition's string. A resolved root that
     * differs from the declared path (a symlinked root, say) must be the one the child receives.
     */
    @Test
    void theLauncherTakesItsDirectoryFromTheDecision() throws java.io.IOException {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("lp-svc-decision");
        try {
            com.lightningpom.agent.exec.ExecutionPolicy policy = com.lightningpom.agent.exec.ExecutionPolicy.enforcing(
                    com.lightningpom.agent.exec.ExecRoots.parse("work=" + root),
                    com.lightningpom.agent.exec.ExecutionEnvironment.baseline());
            com.lightningpom.agent.exec.ExecutionPolicy.Decision decision =
                    policy.decide(root.toString(), Map.of("BUILD_ID", "7"));

            ProcessBuilder builder =
                    com.lightningpom.agent.exec.ProcessLauncher.builder(List.of("sh", "-c", "true"), decision);

            assertEquals(root.toFile().getCanonicalFile(), builder.directory().getCanonicalFile());
            assertEquals("7", builder.environment().get("BUILD_ID"));
            assertFalse(builder.environment().containsKey("LIGHTNINGPOM_AGENT_ENROLLMENT_CODE"));
        } finally {
            try {
                java.nio.file.Files.deleteIfExists(root);
            } catch (java.io.IOException ignored) {
                // the sandbox may refuse the unlink; the assertions do not depend on it
            }
        }
    }

    @Test
    void aJarArgvRunsTheMainClassOnTheWorkingDirectoryClasspath() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "jar",
                ServiceRunMode.JAR,
                "com.example.Main",
                "-Xmx256m",
                "one two",
                null,
                null,
                "/srv/lib",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        List<String> argv = ServiceLaunchers.argv(definition);
        assertEquals("-Xmx256m", argv.get(1));
        assertEquals("-cp", argv.get(2));
        assertTrue(argv.get(3).startsWith("/srv/lib/*"), argv.get(3));
        assertTrue(argv.get(3).endsWith("/srv/lib"), argv.get(3));
        assertEquals("com.example.Main", argv.get(4));
        assertEquals(List.of("one", "two"), argv.subList(5, argv.size()));
    }

    @Test
    void fileAndScriptArgvAreAShellCommand() {
        ServiceDefinitionPayload file = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "f",
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "/usr/bin/thing --flag",
                null,
                "/srv",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertEquals(List.of("sh", "-c", "/usr/bin/thing --flag"), ServiceLaunchers.argv(file));
        ServiceDefinitionPayload script = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "s",
                ServiceRunMode.SCRIPT,
                null,
                null,
                null,
                "echo hi\necho bye",
                SERVICE,
                "/srv",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertEquals(List.of("sh", "-c", "echo hi\necho bye"), ServiceLaunchers.argv(script));
    }
}
