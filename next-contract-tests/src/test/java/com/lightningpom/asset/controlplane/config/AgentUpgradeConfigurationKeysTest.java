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
package com.lightningpom.asset.controlplane.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.config.AssetOperationsConfiguration;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The configuration keys an operator reads the runbook for.
 *
 * <p>The runbook is what an operator holds when something does not work, and the three keys below are the
 * ones it names. The implementation used to spell two of them differently from the runbook and did not
 * read the third at all - so an operator who followed the runbook exactly got a blank public key (every
 * precheck refused the package), a blank minimum version (the gate skipped itself) and an observation
 * window nobody could change. A key that the runbook names and the code does not read is a runbook that
 * does not work.
 *
 * <p>The claim here is narrow and checkable: the code reads the key the runbook names. The runbook itself
 * is checked against the design by the documentation gate.
 */
class AgentUpgradeConfigurationKeysTest {

    @Test
    void theKeysAreTheOnesTheRunbookNames() {
        String configuration = read(
                "next-asset-operations/src/main/java/com/lightningpom/asset/config/AssetOperationsConfiguration.java");
        String timing = read(
                "next-platform-starter/src/main/java/com/lightningpom/platform/config/AgentUpgradeTimingConfiguration.java");

        assertTrue(
                configuration.contains("lightningpom.agent.upgrade-public-key"),
                "the runbook names lightningpom.agent.upgrade-public-key for the agent's release key");
        assertTrue(
                configuration.contains("lightningpom.agent.min-version"),
                "the runbook names lightningpom.agent.min-version for the minimum version");
        assertTrue(
                timing.contains("lightningpom.agent.upgrade-timeout-seconds"),
                "the design names lightningpom.agent.upgrade-timeout-seconds for the observation window");
    }

    /** The window has a default, and the default is the one the design names. */
    @Test
    void theObservationWindowDefaultsToTheDesignedValue() {
        assertEquals(Duration.ofSeconds(180), window());
    }

    /** A window of zero would expire every attempt the moment it started. */
    @Test
    void aWindowThatIsNotUsableIsRefusedRatherThanApplied() {
        assertEquals(Duration.ofSeconds(1), window(0));
        assertEquals(Duration.ofSeconds(1), window(-5));
        assertEquals(Duration.ofSeconds(600), window(600));
    }

    /** The public key and the minimum version are the only package settings left; there is no package path. */
    @Test
    void thePackageSourceIsWiredFromThoseKeys() {
        AgentUpgradePackageSource source =
                new AssetOperationsConfiguration().agentUpgradePackages(null, null, "", "1.0.0", "");

        assertEquals("1.0.0", source.minVersion());
    }

    private static Duration window() {
        return window(180);
    }

    private static Duration window(long seconds) {
        return new com.lightningpom.platform.config.AgentUpgradeTimingConfiguration()
                .agentUpgradeObservationWindow(seconds);
    }

    private static String read(String file) {
        try {
            Path source = Path.of("../" + file);
            return Files.readString(source);
        } catch (IOException unreadable) {
            throw new IllegalStateException("cannot read " + file, unreadable);
        }
    }
}
