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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentLoggingTest {

    @TempDir
    Path dir;

    @AfterEach
    void resetJul() {
        LogManager.getLogManager().reset();
        System.clearProperty("java.util.logging.config.file");
    }

    @Test
    void aLogLineLandsInARollingFileUnderTheChosenPath() throws IOException {
        AgentLogging.install(
                Map.of("LIGHTNINGPOM_AGENT_LOG_FILE", dir.resolve("agent.log").toString()));

        System.getLogger("lightningpom.agent.test").log(System.Logger.Level.INFO, "hello-agent-log");
        for (Handler handler : LogManager.getLogManager().getLogger("").getHandlers()) {
            handler.flush();
        }

        try (Stream<Path> files = Files.list(dir)) {
            List<Path> written = files.filter(p -> p.getFileName().toString().matches("agent\\.log\\.\\d+"))
                    .toList();
            assertEquals(1, written.size(), "the rolling file handler wrote " + written);
            assertTrue(Files.readString(written.get(0)).contains("hello-agent-log"));
        }
    }

    @Test
    void theStandardJulPropertyWinsAndThisClassStepsAside() {
        LogManager.getLogManager().reset();
        System.setProperty(
                "java.util.logging.config.file",
                dir.resolve("custom.properties").toString());

        AgentLogging.install(Map.of());

        assertEquals(
                0,
                LogManager.getLogManager().getLogger("").getHandlers().length,
                "an operator-chosen JUL configuration must not be overwritten");
    }

    @Test
    void anUnopenableFileLeavesTheConsoleRatherThanStoppingTheAgent() {
        AgentLogging.install(Map.of(
                "LIGHTNINGPOM_AGENT_LOG_FILE",
                dir.resolve("missing").resolve("sub").resolve("agent.log").toString()));

        Handler[] handlers = LogManager.getLogManager().getLogger("").getHandlers();
        assertEquals(1, handlers.length, "only the console handler survives an unopenable file");
        assertTrue(handlers[0] instanceof ConsoleHandler);
    }

    @Test
    void theInstalledHandlersUseTheSingleLineFormatJULActuallyReads() {
        AgentLogging.install(
                Map.of("LIGHTNINGPOM_AGENT_LOG_FILE", dir.resolve("format.log").toString()));

        Handler console = LogManager.getLogManager().getLogger("").getHandlers()[0];
        LogRecord record = new LogRecord(Level.INFO, "hello-format");
        record.setLoggerName("lightningpom.agent.test");

        String formatted = ((SimpleFormatter) console.getFormatter()).format(record);
        assertTrue(formatted.contains(" - hello-format"), () -> "formatter ignored the format: " + formatted);
    }

    @Test
    void anUnknownLevelFallsBackToInfoRatherThanFailing() {
        AgentLogging.install(Map.of(
                "LIGHTNINGPOM_AGENT_LOG_LEVEL",
                "LOUD",
                "LIGHTNINGPOM_AGENT_LOG_FILE",
                dir.resolve("agent.log").toString()));

        Logger root = LogManager.getLogManager().getLogger("");
        assertEquals(Level.INFO, root.getLevel());
    }
}
