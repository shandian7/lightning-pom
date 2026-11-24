package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * H2 (2026-11-12): the control plane had log statements and log tests but no logging infrastructure -
 * no file appender, no rotation, no level keys. This guard is deliberately about the configuration, not
 * about a log line: removing the file appender or the rotation policy is the regression it can see.
 */
class LoggingConfigurationInventoryTest {

    @Test
    void theControlPlaneHasAConsoleAndARollingFileAppender() throws IOException {
        String logback = read("next-control-plane/src/main/resources/logback-spring.xml");
        assertTrue(
                logback.contains("org/springframework/boot/logging/logback/console-appender.xml"),
                "the console appender is gone from logback-spring.xml");
        assertTrue(
                logback.contains("org/springframework/boot/logging/logback/file-appender.xml"),
                "the file appender is gone, so a cluster instance is back to terminal-only logs");
        assertTrue(logback.contains("com.lightningpom"), "the platform's own package has no level of its own");

        String yaml = read("next-control-plane/src/main/resources/application.yml");
        assertTrue(yaml.contains("logging:"), "application.yml no longer configures logging at all");
        assertTrue(yaml.contains("file:"), "no file name is configured for the rolling appender");
        assertTrue(
                yaml.contains("max-file-size:") && yaml.contains("max-history:"),
                "the rolling policy lost its size or history bound");
        assertFalse(
                yaml.contains("name: ${LIGHTNINGPOM_LOG_FILE:logs/"),
                "the default log path must not be a relative logs/ tree: the test suite would leave one"
                        + " behind in the module");
    }

    private static String read(String relative) throws IOException {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-core")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
    }
}
