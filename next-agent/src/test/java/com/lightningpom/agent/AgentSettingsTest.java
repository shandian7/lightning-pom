package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentSettingsTest {

    private static final Map<String, String> NO_ENV = Map.of();

    @Test
    void unencryptedWsIsAcceptedAgainstALoopbackHost() {
        AgentSettings settings = AgentSettings.from(
                new String[] {"--server=ws://localhost:8080/api/v1/agent/session", "--name=web-01", "--data=/tmp/agent"
                },
                NO_ENV);

        assertEquals("web-01", settings.agentName());
        assertEquals(URI.create("ws://localhost:8080/api/v1/agent/session"), settings.controlPlane());
        assertEquals(Duration.ofSeconds(15), settings.attemptTimeout());
    }

    @Test
    void unencryptedWsToARemoteHostIsRefused() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(
                        new String[] {"--server=ws://build-farm.internal:2122", "--name=web-01"}, NO_ENV));

        assertTrue(failure.getMessage().contains("wss"), failure.getMessage());
    }

    @Test
    void theOverrideIsStillExplicitAndNamedForWhatItDoes() {
        AgentSettings settings = AgentSettings.from(
                new String[] {
                    "--server=ws://build-farm.internal:2122", "--name=web-01", AgentSettings.ALLOW_INSECURE_OPTION
                },
                NO_ENV);

        assertTrue(settings.unsecuredOverride());
    }

    @Test
    void encryptedWsIsAlwaysFine() {
        AgentSettings settings = AgentSettings.from(
                new String[] {
                    "--server=wss://ops.example.com/api/v1/agent/session",
                    "--name=web-01",
                    "--data=/var/lib/lightningpom"
                },
                NO_ENV);

        assertEquals(Path.of("/var/lib/lightningpom"), settings.dataDirectory());
    }

    @Test
    void environmentSuppliesTheSameSettingsAndFlagsWin() {
        AgentSettings settings = AgentSettings.from(
                new String[0],
                Map.of(
                        "LIGHTNINGPOM_SERVER", "wss://ops.example.com/api/v1/agent/session",
                        "LIGHTNINGPOM_AGENT_NAME", "db-02",
                        "LIGHTNINGPOM_DATA", "/srv/agent"));

        assertEquals("db-02", settings.agentName());

        AgentSettings overridden = AgentSettings.from(
                new String[] {"--name=cli-wins"},
                Map.of(
                        "LIGHTNINGPOM_SERVER", "ws://localhost:1",
                        "LIGHTNINGPOM_AGENT_NAME", "env-loses"));

        assertEquals("cli-wins", overridden.agentName());
    }

    @Test
    void missingOrNonsenseInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AgentSettings.from(new String[] {"--name=web-01"}, NO_ENV));
        assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(new String[] {"--server=ws://localhost:1", "--name="}, NO_ENV));
        assertThrows(
                IllegalArgumentException.class,
                () -> AgentSettings.from(new String[] {"--server=http://localhost:1", "--name=web-01"}, NO_ENV));
    }

    @Test
    void dataDirectoryDefaultsNextToTheProcess() {
        AgentSettings settings =
                AgentSettings.from(new String[] {"--server=ws://127.0.0.1:1", "--name=web-01"}, NO_ENV);

        assertEquals(Path.of("lightningpom-agent"), settings.dataDirectory());
    }
}
