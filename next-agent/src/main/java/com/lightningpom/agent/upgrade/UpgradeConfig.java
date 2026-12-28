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

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What the dispatcher needs to build the upgrade worker, threaded from the daemon through the session
 * client and lifecycle. Null means this agent was started without self-upgrade configured; the worker is then
 * absent and {@code agent.upgrade} is not advertised.
 *
 * @param trust the local anchor, or null when no key is configured
 * @param serviceManager how the helper restarts this agent (none/systemd/winsw)
 * @param serviceManagerPrefix what the helper puts in front of the service manager's commands (sudo, or empty)
 * @param currentVersion the version this process reports in HELLO, for the same-version refusal
 * @param allowDowngrade whether an offer older than {@code currentVersion} is accepted; off unless the operator
 *     passes {@code --allow-downgrade}, because a package that moves backwards is how a fixed machine is put
 *     back on a version with a known hole
 * @param dataDirectory the agent's data directory; staging lives under it
 * @param appHome the install root the helper swaps releases in
 * @param exitHook invoked after the helper is launched; the daemon exits 0 here
 */
public record UpgradeConfig(
        UpgradeTrust trust,
        String serviceManager,
        String serviceManagerPrefix,
        String currentVersion,
        boolean allowDowngrade,
        Path dataDirectory,
        Path appHome,
        Runnable exitHook) {

    /**
     * Derives the install root from the running jar. The releases layout has a {@code releases/} directory at
     * the root; a flat install does not, so the root is the jar's grandparent (app/ sits directly under it).
     *
     * <p>The same walk that names the running release names the install root, so both answers come from one
     * place: a jar reached through the {@code current} pointer resolves to
     * {@code <root>/current/app/next-agent.jar}, and the root is the directory above the one holding
     * {@code releases/}.
     */
    public static Path appHomeFromJar(Path jar) {
        for (Path p = jar.getParent(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("releases"))) {
                return p;
            }
        }
        Path parent = jar.getParent();
        return parent == null ? null : parent.getParent();
    }
}
