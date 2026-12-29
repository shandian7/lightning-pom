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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Applies the explicit {@code PATH} prepend entries for {@link ExecutionEnvironment}, enforcing its path rules. */
final class ExecutionPathPrepend {

    private ExecutionPathPrepend() {}

    static Map<String, String> apply(Map<String, String> environment, List<String> pathPrepend, boolean enforce) {
        Map<String, String> updated = new LinkedHashMap<>(environment);
        String current = updated.getOrDefault("PATH", "");
        StringBuilder combined = new StringBuilder();
        for (String entry : pathPrepend) {
            if (!accepts(entry, enforce)) {
                continue;
            }
            if (combined.length() > 0) {
                combined.append(File.pathSeparator);
            }
            combined.append(entry);
        }
        if (combined.length() > 0) {
            updated.put("PATH", combined + File.pathSeparator + current);
        }
        return updated;
    }

    private static boolean accepts(String entry, boolean enforce) {
        Path path;
        try {
            path = Path.of(entry);
        } catch (InvalidPathException bad) {
            return refuse(
                    new CommandRefusedException("EXEC_ENV_INVALID", "pathPrepend", "a prepend entry is not a path"),
                    enforce);
        }
        if (!path.isAbsolute() || worldWritable(path)) {
            return refuse(
                    new CommandRefusedException(
                            "EXEC_ENV_INVALID",
                            "pathPrepend",
                            "a prepend entry must be absolute and not world-writable"),
                    enforce);
        }
        return true;
    }

    private static boolean refuse(CommandRefusedException refused, boolean enforce) {
        if (enforce) {
            throw refused;
        }
        return false;
    }

    private static boolean worldWritable(Path path) {
        try {
            Object mode = Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            if (mode instanceof Integer permissions) {
                return (permissions & 022) != 0;
            }
        } catch (IOException | UnsupportedOperationException | SecurityException notPosix) {
            return false;
        }
        return false;
    }
}
