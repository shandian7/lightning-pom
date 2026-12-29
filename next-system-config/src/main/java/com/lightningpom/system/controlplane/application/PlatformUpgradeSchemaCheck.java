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

import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.system.controlplane.application.UpgradeJobService.JobView;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Forced-downgrade classification and schema-compatibility inventory checks for platform upgrades. */
final class PlatformUpgradeSchemaCheck {

    private static final Pattern MIGRATION_FILE = Pattern.compile("db/migration/(sqlite|mysql|postgresql)/V(\\d+)__");

    private PlatformUpgradeSchemaCheck() {}

    static boolean isDowngrade(JobView job, ReleaseInfo release) {
        return AgentVersions.isValid(job.fromVersion())
                && AgentVersions.isValid(release.version())
                && AgentVersions.compare(release.version(), job.fromVersion()) < 0;
    }

    /**
     * The forced-downgrade schema check: the staged package must carry its own migration inventory, and its
     * per-dialect ceiling must not sit below the running build's. An absent inventory refuses rather than
     * assumes - "the old binary never had this migration" is exactly the failure the check exists for.
     */
    static void requireSchemaCompatibleForDowngrade(Path target) throws IOException {
        Map<String, Integer> staged = migrationCeiling(target);
        if (staged.isEmpty()) {
            throw new IllegalStateException(
                    "the release package carries no db/migration inventory; refusing a downgrade whose schema"
                            + " compatibility cannot be checked");
        }
        List<String> refusals = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : runningMigrationCeiling().entrySet()) {
            Integer targetMax = staged.get(entry.getKey());
            if (targetMax == null || targetMax < entry.getValue()) {
                refusals.add(entry.getKey() + ": running V" + entry.getValue() + " vs staged "
                        + (targetMax == null ? "absent" : "V" + targetMax));
            }
        }
        if (!refusals.isEmpty()) {
            throw new IllegalStateException("schema compatibility refused for this downgrade: " + refusals);
        }
    }

    private static Map<String, Integer> migrationCeiling(Path root) throws IOException {
        Map<String, Integer> ceilings = new HashMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Matcher matcher = MIGRATION_FILE.matcher(file.toString().replace('\\', '/'));
                if (matcher.find()) {
                    ceilings.merge(matcher.group(1), Integer.parseInt(matcher.group(2)), Math::max);
                }
            }
        }
        return ceilings;
    }

    private static Map<String, Integer> runningMigrationCeiling() {
        Map<String, Integer> ceilings = new HashMap<>();
        String classpath = System.getProperty("java.class.path", "");
        for (String entry : classpath.split(Pattern.quote(File.pathSeparator))) {
            if (entry.isBlank()) {
                continue;
            }
            Path path = Path.of(entry);
            if (Files.isDirectory(path)) {
                recordDirectoryMigrations(path, ceilings);
            } else if (entry.endsWith(".jar")) {
                recordJarMigrations(path, ceilings);
            }
        }
        return ceilings;
    }

    private static void recordDirectoryMigrations(Path path, Map<String, Integer> ceilings) {
        Path migrations = path.resolve("db/migration");
        if (!Files.isDirectory(migrations)) {
            return;
        }
        try {
            ceilings.putAll(migrationCeiling(migrations));
        } catch (IOException bestEffortFailure) {
            // an unreadable directory proves nothing; skip it

            System.getLogger(PlatformUpgradeExecutor.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private static void recordJarMigrations(Path path, Map<String, Integer> ceilings) {
        try (JarFile jar = new JarFile(path.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                recordMigration(entries.nextElement().getName(), ceilings);
            }
        } catch (IOException bestEffortFailure) {
            // an unreadable jar proves nothing; skip it

            System.getLogger(PlatformUpgradeExecutor.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private static void recordMigration(String name, Map<String, Integer> ceilings) {
        Matcher matcher = MIGRATION_FILE.matcher(name);
        if (matcher.find()) {
            ceilings.merge(matcher.group(1), Integer.parseInt(matcher.group(2)), Math::max);
        }
    }
}
