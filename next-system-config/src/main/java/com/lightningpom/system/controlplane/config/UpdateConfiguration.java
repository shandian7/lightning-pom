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
package com.lightningpom.system.controlplane.config;

import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.RestartHook;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class UpdateConfiguration {

    private static final Logger log = LoggerFactory.getLogger(UpdateConfiguration.class);

    /** Where the delivery keeps its {@code releases/} and {@code current} pointer. */
    @Bean
    Path upgradeInstallRoot(@Value("${lightningpom.upgrade.install-root:}") String root) {
        return root.isBlank() ? Path.of(".") : Path.of(root);
    }

    /**
     * The deployment's restart answer. An explicit {@code restart-command} always wins. When it is blank
     * this falls back to the delivery's own {@code <install-root>/bin/restart.sh}, so a standard install closes
     * the upgrade loop out of the box while a bespoke deployment keeps full control. With neither present the
     * hook records and refuses: the executor then reports the restart was not requested instead of pretending
     * the process came back.
     *
     * <p>The executable is a {@link CommandRestartHook}, which runs the command bounded and reports its exit
     * code and output - a hook that only logged and returned true would turn an unconfigured deployment into a
     * false "upgraded" job.
     */
    @Bean
    RestartHook restartHook(
            @Value("${lightningpom.upgrade.restart-command:}") String command,
            @Value("${lightningpom.upgrade.restart-timeout-seconds:60}") long timeoutSeconds,
            Path upgradeInstallRoot) {
        List<String> argv = CommandRestartHook.parse(command);
        if (argv.isEmpty()) {
            Path delivery = upgradeInstallRoot.resolve("bin").resolve("restart.sh");
            if (Files.isRegularFile(delivery) && Files.isExecutable(delivery)) {
                argv = List.of(delivery.toAbsolutePath().toString());
                log.info("no restart-command configured; using the delivery's {}", delivery);
            }
        }
        if (argv.isEmpty()) {
            log.warn(
                    "an upgrade asked to restart but neither lightningpom.upgrade.restart-command nor the"
                            + " delivery's bin/restart.sh is available; the executor will report the restart as"
                            + " not requested ({})",
                    "upgrade");
            return reason -> false;
        }
        return new CommandRestartHook(argv, Duration.ofSeconds(timeoutSeconds));
    }

    /**
     * The pre-upgrade backup. A blank command means this deployment has no backup step, and the executor
     * refuses to swap the pointer for that - unless {@code require-backup=false} says the risk was accepted out
     * loud, which is the one place this build lets an operator trade the rollback plan for convenience.
     *
     * <p>What the command prints on success is recorded on the job as the artifact, so an operator reading the
     * progress card sees which file or dump the upgrade was taken against: {@code mysqldump ... && echo
     * /var/backups/lightningpom-$(date +%s).sql} is the shape this is meant for.
     */
    @Bean
    BackupHook backupHook(
            @Value("${lightningpom.upgrade.backup-command:}") String command,
            @Value("${lightningpom.upgrade.backup-timeout-seconds:900}") long timeoutSeconds) {
        List<String> argv = CommandRestartHook.parse(command);
        if (argv.isEmpty()) {
            return reason -> {
                log.info(
                        "no pre-upgrade backup step is configured ({}); the executor decides whether that is"
                                + " acceptable for this deployment",
                        reason);
                return Optional.empty();
            };
        }
        return new CommandBackupHook(argv, Duration.ofSeconds(timeoutSeconds));
    }
}
