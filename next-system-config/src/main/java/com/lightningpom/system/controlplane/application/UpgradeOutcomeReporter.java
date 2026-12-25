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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * The new process's own report of how the upgrade it is the result of went (upgrade centre P2).
 *
 * <p>The old process cannot know: it writes a result file, switches the pointer and exits. This runner is the
 * first thing the new process does - it reads that file and, if the pointer still names the version it
 * brought up, declares the job {@code SUCCEEDED}. If the pointer was rolled back underneath it, the job is
 * {@code ROLLED_BACK} already and there is nothing to say.
 *
 * <p>It is deliberately not a health check of {@code /actuator/health}: that endpoint only proves *a*
 * process is up, not that this process is the one that was installed.
 */
@Component
@Order(StartupPhases.OPERATIONAL)
public class UpgradeOutcomeReporter implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(UpgradeOutcomeReporter.class);
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern TO = Pattern.compile("\"to\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern BACKUP = Pattern.compile("\"backup\"\\s*:\\s*\"([^\"]*)\"");

    private final UpgradeJobStore jobs;
    private final UpgradeJobService service;
    private final Path installRoot;
    private final Clock clock;

    public UpgradeOutcomeReporter(UpgradeJobStore jobs, UpgradeJobService service, Path installRoot, Clock clock) {
        this.jobs = jobs;
        this.service = service;
        this.installRoot = installRoot;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        Path result = installRoot.resolve("run/upgrade-result.json");
        if (!Files.isRegularFile(result)) {
            return;
        }
        try {
            String body = Files.readString(result);
            Matcher id = ID.matcher(body);
            Matcher to = TO.matcher(body);
            if (!id.find() || !to.find()) {
                return;
            }
            var job = jobs.find(UUID.fromString(id.group(1)));
            if (job == null || job.stage() != UpgradeStage.HEALTH_CHECK) {
                return;
            }
            String pointer = Files.readString(installRoot.resolve("current")).trim();
            if (!pointer.equals(to.group(1))) {
                log.info("upgrade {} is not the running release; the rollback already reported it", job.id());
                return;
            }
            // The backup the upgrade was taken against travels to the finished job: this row is what an
            // operator reads weeks later, when what they need is which dump to restore from.
            Matcher backup = BACKUP.matcher(body);
            String detail = backup.find() && !backup.group(1).isBlank()
                    ? "the new process is up; " + backup.group(1).replace("\\\"", "\"")
                    : "the new process is up";
            service.advance(UUID.fromString(id.group(1)), UpgradeStage.SUCCEEDED, 100, detail);
        } catch (Exception refused) {
            // A reporter that cannot read the file must not stop the process from starting.
            log.warn("the upgrade result file could not be read: {}", refused.getMessage());
        }
    }

    /** Exposed for the executor's tests and for an operator script; not a route. */
    public Instant now() {
        return clock.instant();
    }
}
