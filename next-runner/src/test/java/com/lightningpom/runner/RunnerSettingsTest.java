package com.lightningpom.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The runner's own settings: the agent's rules minus the ones no runner option can express. */
class RunnerSettingsTest {

    @Test
    void theSharedOptionsMeanTheSameThingTheyDoForAnAgent() {
        RunnerSettings settings = RunnerSettings.from(
                new String[] {"--server=wss://control.example", "--name=build-01", "--data=/tmp/r", "--code=secret-code"
                },
                Map.of());

        assertEquals(URI.create("wss://control.example"), settings.controlPlane());
        assertEquals("build-01", settings.runnerName());
        assertEquals(Path.of("/tmp/r"), settings.dataDirectory());
        assertEquals("secret-code", settings.enrollmentCode());
    }

    @Test
    void environmentFallbacksAndTheBlankCodeRuleMirrorTheAgent() {
        RunnerSettings fromEnv = RunnerSettings.from(
                new String[0],
                Map.of(
                        "LIGHTNINGPOM_SERVER", "ws://127.0.0.1:8080",
                        "LIGHTNINGPOM_RUNNER_NAME", "build-02",
                        "LIGHTNINGPOM_RUNNER_ENROLLMENT_CODE", "  "));
        assertEquals(URI.create("ws://127.0.0.1:8080"), fromEnv.controlPlane());
        assertEquals("build-02", fromEnv.runnerName());
        assertNull(fromEnv.enrollmentCode(), "a blank code is no code: the runner may already be enrolled");
        assertEquals(Path.of("lightningpom-runner"), fromEnv.dataDirectory());
    }

    @Test
    void plainWsToARemoteHostIsRefusedUnlessTheOverrideIsDeliberate() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RunnerSettings.from(new String[] {"--server=ws://control.example"}, Map.of()));
        assertEquals(
                URI.create("ws://control.example"),
                RunnerSettings.from(
                                new String[] {"--server=ws://control.example", "--name=build-01", "--allow-insecure-ws"
                                },
                                Map.of())
                        .controlPlane());
        // Loopback is the one host plain ws is for without an override.
        assertEquals(
                URI.create("ws://127.0.0.1:8080"),
                RunnerSettings.from(new String[] {"--server=ws://127.0.0.1:8080", "--name=build-01"}, Map.of())
                        .controlPlane());
    }

    @Test
    void aMissingServerOrNameIsAStartFailureNotALaterMystery() {
        assertThrows(IllegalArgumentException.class, () -> RunnerSettings.from(new String[0], Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> RunnerSettings.from(new String[] {"--server=wss://control.example"}, Map.of()));
    }
}
