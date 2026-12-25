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

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/**
 * The agent's logging infrastructure (H2, 2026-11-12). The daemon speaks through {@link System.Logger},
 * which the JDK backs with {@code java.util.logging}; before this class that meant console-only, no file,
 * no rotation - the same gap the control plane closed with {@code logback-spring.xml}, on the other stack.
 *
 * <p>Installs a console handler and a rolling file handler on the root logger, so every
 * {@code lightningpom.agent*} logger inherits them. The standard JUL system properties win: an operator who
 * sets {@code -Djava.util.logging.config.file} (or {@code .config.class}) has already chosen a
 * configuration and this class steps aside. Otherwise the file lands in the JVM temp directory by default
 * ({@code LIGHTNINGPOM_AGENT_LOG_FILE} overrides) so a test run leaves no {@code logs/} tree beside the data
 * directory, and the level is {@code LIGHTNINGPOM_AGENT_LOG_LEVEL} (default {@code INFO}).
 */
public final class AgentLogging {

    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final int FILE_COUNT = 30;

    private AgentLogging() {}

    public static void install(Map<String, String> env) {
        if (System.getProperty("java.util.logging.config.file") != null
                || System.getProperty("java.util.logging.config.class") != null) {
            return;
        }
        LogManager manager = LogManager.getLogManager();
        manager.reset();
        Level level = level(env.getOrDefault("LIGHTNINGPOM_AGENT_LOG_LEVEL", "INFO"));
        System.setProperty("java.util.logging.SimpleFormatter.format", "%1$tF %1$tT %4$s %3$s - %5$s%6$s%n");
        Logger root = manager.getLogger("");
        root.setLevel(level);
        ConsoleHandler console = new ConsoleHandler();
        console.setLevel(level);
        console.setFormatter(new SimpleFormatter());
        root.addHandler(console);
        String file = env.getOrDefault(
                "LIGHTNINGPOM_AGENT_LOG_FILE", System.getProperty("java.io.tmpdir") + "/lightningpom-agent.log");
        try {
            FileHandler rolling = new FileHandler(file, MAX_FILE_BYTES, FILE_COUNT, true);
            rolling.setLevel(level);
            rolling.setFormatter(new SimpleFormatter());
            root.addHandler(rolling);
        } catch (IOException e) {
            // A file that cannot be opened must not stop the agent from running; the console still has it.
            root.log(Level.WARNING, "cannot open the agent log file at " + file + "; console only", e);
        }
    }

    private static Level level(String name) {
        try {
            return Level.parse(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Level.INFO;
        }
    }
}
