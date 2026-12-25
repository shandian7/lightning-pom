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
package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentSettingsTest {

    private static final Map<String, String> NO_ENV = Map.of();

    /** "/srv/build" is not absolute on Windows, so the portable root is the platform temp directory. */
    private static final String EXEC_ROOT = "build="
            + Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("lp-exec-root");

    @Test
    void unencryptedWsIsAcceptedAgainstALoopbackHost() {
        AgentSettings settings = AgentSettings.from(
                new String[] {"--server=ws://localhost:8080/api/v1/agent/session", "--name=web-01", "--data=/tmp/agent"
                },
                NO_ENV);

        assertEquals("web-01", settings.agentName());
        assertEquals(URI.create("ws://localhost:8080/api/v1/agent/session"), settings.controlPlane());
        assertEquals(Duration.ofSeconds(15), settings.attemptTimeout());
    }

    @Test
    void unencryptedWsToARemoteHostIsRefused() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(
                        new String[] {"--server=ws://build-farm.internal:2122", "--name=web-01"}, NO_ENV));

        assertTrue(failure.getMessage().contains("wss"), failure.getMessage());
    }

    @Test
    void theOverrideIsStillExplicitAndNamedForWhatItDoes() {
        AgentSettings settings = AgentSettings.from(
                new String[] {
                    "--server=ws://build-farm.internal:2122", "--name=web-01", AgentSettings.ALLOW_INSECURE_OPTION
                },
                NO_ENV);

        assertTrue(settings.unsecuredOverride());
    }

    @Test
    void aDowngradeIsOffUnlessTheMachineSaysSo() {
        AgentSettings off = AgentSettings.from(new String[] {"--server=ws://localhost:8080", "--name=web-01"}, NO_ENV);
        assertFalse(off.allowDowngrade(), "the default is the safe direction: no package moves backwards");

        AgentSettings viaOption = AgentSettings.from(
                new String[] {"--server=ws://localhost:8080", "--name=web-01", AgentSettings.ALLOW_DOWNGRADE_OPTION},
                NO_ENV);
        assertTrue(viaOption.allowDowngrade(), "the operator standing at the machine can turn it on");

        AgentSettings viaEnv = AgentSettings.from(
                new String[] {"--server=ws://localhost:8080", "--name=web-01"},
                Map.of("LIGHTNINGPOM_AGENT_ALLOW_DOWNGRADE", "true"));
        assertTrue(viaEnv.allowDowngrade(), "the environment switch is the same switch");
    }

    @Test
    void theRestartPathThroughPolkitIsAServiceManagerOfItsOwn() {
        AgentSettings viaOption = AgentSettings.from(
                new String[] {
                    "--server=wss://ops.example.com/api/v1/agent/session",
                    "--name=web-01",
                    "--serviceManager=systemd-polkit"
                },
                NO_ENV);

        assertEquals(AgentSettings.SERVICE_MANAGER_SYSTEMD_POLKIT, viaOption.serviceManager());
    }

    @Test
    void encryptedWsIsAlwaysFine() {
        AgentSettings settings = AgentSettings.from(
                new String[] {
                    "--server=wss://ops.example.com/api/v1/agent/session",
                    "--name=web-01",
                    "--data=/var/lib/lightningpom"
                },
                NO_ENV);

        assertEquals(Path.of("/var/lib/lightningpom"), settings.dataDirectory());
    }

    @Test
    void environmentSuppliesTheSameSettingsAndFlagsWin() {
        AgentSettings settings = AgentSettings.from(
                new String[0],
                Map.of(
                        "LIGHTNINGPOM_SERVER", "wss://ops.example.com/api/v1/agent/session",
                        "LIGHTNINGPOM_AGENT_NAME", "db-02",
                        "LIGHTNINGPOM_DATA", "/srv/agent"));

        assertEquals("db-02", settings.agentName());

        AgentSettings overridden = AgentSettings.from(
                new String[] {"--name=cli-wins"},
                Map.of(
                        "LIGHTNINGPOM_SERVER", "ws://localhost:1",
                        "LIGHTNINGPOM_AGENT_NAME", "env-loses"));

        assertEquals("cli-wins", overridden.agentName());
    }

    @Test
    void missingOrNonsenseInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AgentSettings.from(new String[] {"--name=web-01"}, NO_ENV));
        assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(new String[] {"--server=ws://localhost:1", "--name="}, NO_ENV));
        assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(new String[] {"--server=http://localhost:1", "--name=web-01"}, NO_ENV));
    }

    @Test
    void dataDirectoryDefaultsNextToTheProcess() {
        AgentSettings settings =
                AgentSettings.from(new String[] {"--server=ws://127.0.0.1:1", "--name=web-01"}, NO_ENV);

        assertEquals(Path.of("lightningpom-agent"), settings.dataDirectory());
    }

    private static final String SERVER = "--server=ws://127.0.0.1:1";

    private static AgentSettings settingsWith(String... extra) {
        String[] args = new String[extra.length + 2];
        args[0] = SERVER;
        args[1] = "--name=web-01";
        System.arraycopy(extra, 0, args, 2, extra.length);
        return AgentSettings.from(args, NO_ENV);
    }

    @Test
    void theResolvedPolicyUsesTheRootsAndModeTheOperatorSet() {
        AgentSettings enforce =
                settingsWith("--execRoots=" + EXEC_ROOT, "--execPolicy=enforce", "--execPolicyShadowUntil=2030-01-01");
        com.lightningpom.agent.exec.ExecutionPolicy policy =
                enforce.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z"));
        assertTrue(policy.enforcing());
        assertTrue(policy.roots().enabled());
        assertEquals(java.util.Set.of("build"), policy.roots().rootIds());

        AgentSettings shadow =
                settingsWith("--execRoots=" + EXEC_ROOT, "--execPolicy=shadow", "--execPolicyShadowUntil=2030-01-01");
        assertFalse(shadow.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z"))
                .enforcing());
    }

    @Test
    void aFreshInstallDefaultsToEnforceSoNoRootsMeansNoStart() {
        AgentSettings settings = settingsWith();

        assertEquals(AgentSettings.EXEC_POLICY_ENFORCE, settings.execPolicyMode());
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> settings.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z")));
        assertTrue(
                failure.getMessage().contains("--execRoots"),
                "an operator who has not said where work may happen is told, not quietly allowed: "
                        + failure.getMessage());
    }

    @Test
    void enforceWithoutARootIsRefusedAtStartup() {
        AgentSettings settings = settingsWith("--execPolicy=enforce");
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> settings.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z")));
        assertTrue(failure.getMessage().contains("--execRoots"), failure.getMessage());
    }

    @Test
    void shadowWithRootsRequiresASunsetDate() {
        AgentSettings settings = settingsWith("--execRoots=" + EXEC_ROOT, "--execPolicy=shadow");
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> settings.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z")));
        assertTrue(failure.getMessage().contains("--execPolicyShadowUntil"), failure.getMessage());
    }

    @Test
    void anExpiredShadowDeadlineRefusesTheAgentAtStartup() {
        AgentSettings settings =
                settingsWith("--execRoots=" + EXEC_ROOT, "--execPolicy=shadow", "--execPolicyShadowUntil=2020-01-01");
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> settings.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z")));
        assertTrue(failure.getMessage().contains("ended"), failure.getMessage());
    }

    @Test
    void aMachineWithoutRootsStillGetsTheEnvironmentBaselineUnderShadow() {
        AgentSettings settings = settingsWith("--execPolicy=shadow");
        com.lightningpom.agent.exec.ExecutionPolicy policy =
                settings.resolvedExecutionPolicy(java.time.Instant.parse("2026-06-01T00:00:00Z"));
        assertFalse(policy.roots().enabled());
        assertFalse(policy.enforcing());
    }
}
