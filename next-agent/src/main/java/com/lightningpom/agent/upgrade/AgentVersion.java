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
package com.lightningpom.agent.upgrade;

import com.lightningpom.core.system.InstalledVersion;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * What this agent calls itself.
 *
 * <p>The agent used to announce a hard-coded {@code "1.0.0"}, which made every upgrade unsatisfiable in
 * two separate ways. The precheck refuses a package that is not newer than the running agent, so a
 * machine that announces {@code 1.0.0} could only ever be offered something above {@code 1.0.0} - and the
 * success verdict compares the offered version with the announced one for equality, so the verdict could
 * never land either. This repository's delivery version at the time, {@code 0.0.1-SNAPSHOT}, was read
 * by the precheck as "older than 1.0.0" and refused outright.
 *
 * <p>The derivation itself now lives in {@link InstalledVersion}, shared with the control plane: both
 * sides were answering "what version am I" and the platform's answer was broken. Only the agent's own
 * constants stay here - the fallback ({@code 1.0.0}, chosen so an unreadable installation is treated as
 * old and therefore upgradeable) and the jar name it ships under.
 *
 * <p>Everything here is about the agent's own installation. No path in this class ever comes from a
 * peer, so the admission-point rule that governs the tenant file face does not apply - the same
 * exemption the upgrade staging root already holds.
 */
public final class AgentVersion {

    /**
     * The fallback: what an agent says when its installation says nothing. Chosen so that a machine
     * with no readable version is treated as an old one - an upgrade to it is possible, and the
     * precheck's minimum-version gate still has something to compare against.
     */
    public static final String FALLBACK = "1.0.0";

    /** A jar named for its version, as the flat layout shipped it: {@code next-agent-1.2.3.jar}. */
    private static final Pattern VERSIONED_JAR = Pattern.compile("next-agent-(.+)\\.jar");

    private AgentVersion() {}

    /**
     * The version this agent announces, resolved once per process. A jar's location cannot change while
     * the process runs, so the answer is stable and the file is read at most once.
     */
    public static String current() {
        return InstalledVersion.current(AgentVersion.class, VERSIONED_JAR, FALLBACK);
    }

    /**
     * The version announced for a given installation root, derived from the jar the agent runs from.
     * Separated from {@link #current()} so the derivation can be tested against a real layout.
     *
     * @param jar the jar this process was started from; may be null when the location cannot be read
     */
    public static String of(Path jar) {
        return InstalledVersion.of(jar, VERSIONED_JAR, FALLBACK);
    }
}
