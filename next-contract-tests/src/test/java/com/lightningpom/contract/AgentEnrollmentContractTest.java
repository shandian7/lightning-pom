package com.lightningpom.contract;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.lightningpom.agent.AgentDaemon;
import com.lightningpom.agent.AgentSettings;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.enroll.EnrollmentCode;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.session.SessionPaths;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A brand-new machine joins a tenant through the shipped agent binary.
 *
 * <p>Everything else in this module assumes an agent already exists: the contract tests enroll by calling
 * {@code RegisterAgentUseCase} in-process, which is exactly why "a machine comes under management" could be
 * broken in the delivered product while every test stayed green. This test drives the daemon instead, gives it
 * nothing but a one-time code, and waits for a row the control plane has never seen.
 *
 * <p>The second half is the reason the local marker exists. A code can be spent once, so an agent that
 * re-presented it on every restart would be refused for a reason that looks like an attack on its own
 * credentials — and the refusal has to be what a restarted agent does when it genuinely has no identity on
 * file, not what it does every time.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class AgentEnrollmentContractTest {

    private static final String DATABASE = "target/enroll-contract-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private AgentStore agents;

    /** The shape the test is really about: no row, then the row, then no second row. */
    @Test
    void aFreshMachineWithOneCodeBecomesAnAgent(@TempDir Path dataDir) throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        String secret = "enroll-" + UUID.randomUUID();
        String name = "web-fresh-" + UUID.randomUUID().toString().substring(0, 8);
        mintCode(tenant, name, EnrollmentCode.digestOf(secret));

        AgentSettings settings = new AgentSettings(
                endpoint(),
                name,
                dataDir,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                secret,
                null,
                null,
                null,
                "",
                AgentSettings.EXEC_POLICY_SHADOW,
                null,
                false);
        Thread daemon = startDaemon(settings, "enrolling-daemon");

        try {
            AgentRecord enrolled = awaitAgent(tenant);
            String storedKey =
                    new AgentKeyStore(dataDir).loadOrGenerate().publicKey().toHex();
            assertEquals(
                    storedKey,
                    enrolled.publicKey(),
                    "the row is keyed by the pair this machine generated, not by a name it declared");
            assertEquals(name, enrolled.name());
            assertEquals(
                    storedKey,
                    awaitMarker(dataDir.resolve("agent-enrolled")),
                    "the spent code is recorded next to the key it was spent for, which is what keeps the"
                            + " next restart from re-presenting a used-up credential");

            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));

            // Restart on the same data directory: no new row, and no second attempt with a spent code.
            Thread again = startDaemon(settings, "restarted-daemon");
            try {
                awaitAgent(tenant);
                assertEquals(
                        1,
                        agents.list(tenant).size(),
                        "a restart enrolls nobody twice; the marker means the code stays unspent-again");
            } finally {
                again.interrupt();
                again.join(Duration.ofSeconds(10));
            }
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    /**
     * The other side of the marker: a machine with no identity file and a code that has already been spent is
     * refused, and it must be refused <em>quietly and finally</em> rather than reconnecting forever. A daemon that
     * spun would look like a network problem to an operator while the actual fact is "this code is used up".
     */
    @Test
    void aSpentCodeOnAFreshMachineIsRefusedAndTheDaemonStopsRatherThanSpinning(@TempDir Path dataDir) throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        String secret = "spent-" + UUID.randomUUID();
        String name = "web-spent-" + UUID.randomUUID().toString().substring(0, 8);
        mintCode(tenant, name, EnrollmentCode.digestOf(secret));

        AgentSettings settings = new AgentSettings(
                endpoint(),
                name,
                dataDir,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                secret,
                null,
                null,
                null,
                "",
                AgentSettings.EXEC_POLICY_SHADOW,
                null,
                false);
        registerOnce(tenant, name, secret);

        Thread daemon = startDaemon(settings, "spent-code-daemon");
        daemon.join(Duration.ofSeconds(20));

        assertFalse(
                daemon.isAlive(),
                "the daemon kept retrying a code that can never be spent twice; a refused credential is a"
                        + " configuration problem an operator has to notice, not a network blip");
        assertEquals(
                1,
                agents.list(tenant).size(),
                "and it enrolled nobody on the way out -- the row from the first machine is still the only one");
    }

    /**
     * Spend the code the way a machine that got here first would: through the HTTP entry point, with a key that
     * is not this machine's. The row it creates is what the second daemon must NOT be allowed to duplicate.
     */
    private void registerOnce(TenantId tenant, String name, String secret) throws Exception {
        String body = "{\"code\":\"" + secret + "\",\"publicKey\":\"" + "302a300506032b6570032100" + "ab".repeat(32)
                + "\",\"agentVersion\":\"1.0.0\"}";
        try (HttpClient client = HttpClient.newHttpClient()) {
            int status = client.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + port + SessionPaths.AGENT_ENROLLMENT))
                                    .header("Content-Type", "application/json")
                                    .POST(BodyPublishers.ofString(body))
                                    .build(),
                            BodyHandlers.discarding())
                    .statusCode();
            assertEquals(201, status, "the first machine must have been enrolled");
        }
    }

    private void mintCode(TenantId tenant, String agentName, String digest) {
        codes.save(new EnrollmentRecord(
                digest, tenant, agentName, "operator", Instant.now().plusSeconds(600), null));
    }

    private URI endpoint() {
        return URI.create("ws://127.0.0.1:" + port + SessionPaths.AGENT_SESSION);
    }

    private Thread startDaemon(AgentSettings settings, String threadName) {
        return Thread.ofPlatform().name(threadName).daemon().start(() -> new AgentDaemon(settings).run());
    }

    private AgentRecord awaitAgent(TenantId tenant) {
        await().atMost(Duration.ofSeconds(30))
                .alias("the machine becomes an agent in tenant " + tenant)
                .until(() -> agents.list(tenant).size() == 1);
        return agents.list(tenant).getFirst();
    }

    /**
     * The marker is awaited rather than sampled once, and that is not smoothing over a timing problem: the row
     * this test already waited for is created <em>inside</em> the enrollment request, while the marker is written
     * by the machine afterwards, only once the response comes back - {@code AgentEnrollment.ensureEnrolled}
     * posts, then marks. "The row exists" therefore carries no information about "the file exists", and reading
     * the file once fails whenever this poll happens to win the race. What stays asserted is the content the
     * daemon either writes or never writes at all.
     */
    private static String awaitMarker(Path marker) throws IOException {
        await().atMost(Duration.ofSeconds(30))
                .alias("no enrollment marker at " + marker
                        + " within 30s - without it this machine would present its spent code again on the"
                        + " next restart")
                .until(() -> {
                    try {
                        return !Files.readString(marker).trim().isEmpty();
                    } catch (IOException _) {
                        // the machine's own thread creates this file a moment after the row appears
                        return false;
                    }
                });
        return Files.readString(marker).trim();
    }
}
