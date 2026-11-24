package com.lightningpom.agent.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ServiceLaunchersTest {

    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String AGENT = UUID.randomUUID().toString();

    @Test
    void tokenizeGroupsQuotedSpansIntoSingleArguments() {
        assertEquals(
                List.of("-Dx=a b", "-jar", "foo.jar", "c d"),
                ServiceLaunchers.tokenize("-Dx=\"a b\" -jar foo.jar 'c d'"));
        assertEquals(List.of(""), ServiceLaunchers.tokenize("\"\""));
        assertEquals(List.of(), ServiceLaunchers.tokenize("   "));
        assertEquals(List.of(), ServiceLaunchers.tokenize(null));
    }

    @Test
    void tokenizeRefusesAnUnclosedQuote() {
        assertThrows(IllegalArgumentException.class, () -> ServiceLaunchers.tokenize("-Dx=\"abc"));
        assertThrows(IllegalArgumentException.class, () -> ServiceLaunchers.tokenize("it's"));
    }

    @Test
    void aJarArgvRunsTheMainClassOnTheWorkingDirectoryClasspath() {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "jar",
                ServiceRunMode.JAR,
                "com.example.Main",
                "-Xmx256m",
                "one two",
                null,
                null,
                "/srv/lib",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        List<String> argv = ServiceLaunchers.argv(definition);
        assertEquals("-Xmx256m", argv.get(1));
        assertEquals("-cp", argv.get(2));
        assertTrue(argv.get(3).startsWith("/srv/lib/*"), argv.get(3));
        assertTrue(argv.get(3).endsWith("/srv/lib"), argv.get(3));
        assertEquals("com.example.Main", argv.get(4));
        assertEquals(List.of("one", "two"), argv.subList(5, argv.size()));
    }

    @Test
    void fileAndScriptArgvAreAShellCommand() {
        ServiceDefinitionPayload file = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "f",
                ServiceRunMode.FILE,
                null,
                null,
                null,
                "/usr/bin/thing --flag",
                null,
                "/srv",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertEquals(List.of("sh", "-c", "/usr/bin/thing --flag"), ServiceLaunchers.argv(file));
        ServiceDefinitionPayload script = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "s",
                ServiceRunMode.SCRIPT,
                null,
                null,
                null,
                "echo hi\necho bye",
                SERVICE,
                "/srv",
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        assertEquals(List.of("sh", "-c", "echo hi\necho bye"), ServiceLaunchers.argv(script));
    }
}
