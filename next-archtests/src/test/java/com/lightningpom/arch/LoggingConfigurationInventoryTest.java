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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * H2 (2026-11-12): the control plane had log statements and log tests but no logging infrastructure -
 * no file appender, no rotation, no level keys. This guard is deliberately about the configuration, not
 * about a log line: removing the file appender or the rotation policy is the regression it can see.
 *
 * <p>After the split each service ships its own copy of these two files; every one of them is checked, so a
 * service added to the delivery without the appenders cannot hide behind its siblings.
 */
class LoggingConfigurationInventoryTest {

    private static final List<String> SERVICES = List.of(
            "next-access-gateway",
            "next-identity-access",
            "next-asset-operations",
            "next-pipeline-build",
            "next-aigc",
            "next-observability",
            "next-system-config",
            "next-audit-service");

    @Test
    void theControlPlaneHasAConsoleAndARollingFileAppender() throws IOException {
        for (String service : SERVICES) {
            String logback = read(service + "/src/main/resources/logback-spring.xml");
            assertTrue(
                    logback.contains("org/springframework/boot/logging/logback/console-appender.xml"),
                    service + ": the console appender is gone from logback-spring.xml");
            assertTrue(
                    logback.contains("org/springframework/boot/logging/logback/file-appender.xml"),
                    service + ": the file appender is gone, so a cluster instance is back to terminal-only logs");
            assertTrue(logback.contains("com.lightningpom"), service + ": the platform's own package has no level");

            String yaml = read(service + "/src/main/resources/application.yml");
            assertTrue(yaml.contains("logging:"), service + ": application.yml no longer configures logging");
            assertTrue(yaml.contains("file:"), service + ": no file name is configured for the rolling appender");
            assertTrue(
                    yaml.contains("max-file-size:") && yaml.contains("max-history:"),
                    service + ": the rolling policy lost its size or history bound");
            assertFalse(
                    yaml.contains("name: ${LIGHTNINGPOM_LOG_FILE:logs/"),
                    service + ": the default log path must not be a relative logs/ tree: the test suite would leave one"
                            + " behind in the module");
        }
    }

    private static String read(String relative) throws IOException {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
    }
}
