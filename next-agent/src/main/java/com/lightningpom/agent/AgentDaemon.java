package com.lightningpom.agent;

import com.lightningpom.agent.docker.LocalDockerDaemon;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.HostMetricsSampler;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.ReconnectPolicy;
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.agent.upgrade.UpgradeTrust;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The agent's whole job: hold one identity, keep one outbound session open, and come back with
 * backoff when it ends.
 *
 * <p>Reconnecting is not a re-enrollment. Identity is the key pair in the data directory, so the
 * control plane resolves the same agent row each time an episode begins.
 */
public final class AgentDaemon {

    private static final Logger LOG = System.getLogger("lightningpom.agent");

    private final AgentSettings settings;

    public AgentDaemon(AgentSettings settings) {
        this.settings = settings;
    }

    public void run() {
        AgentKeyStore.AgentIdentity identity = loadIdentity();
        ReconnectPolicy policy = ReconnectPolicy.standard();

        // Partials live under the agent's own data directory, never inside a root it exposes: a half
        // received file in the managed tree would be visible to whoever reads that tree.
        AgentFileRoles files = AgentFileRoles.open(settings.resolvedFileRoots(), settings.dataDirectory());

        // One probe, one answer: the engine either answered or it did not, and both doors - Docker and
        // Swarm - hang off that same fact. A machine without an engine advertises neither.
        LocalDockerDaemon docker = new LocalDockerDaemon();
        boolean hasEngine = dockerAvailable(docker);

        UpgradeConfig upgradeConfig = upgradeConfig(settings);

        // Built here, once, from the operator's own settings: the roots and the mode are local decisions, and
        // a bad combination (enforce with no root, or a lapsed shadow deadline) stops the agent at boot rather
        // than turning every command into a surprise refusal.
        com.lightningpom.agent.exec.ExecutionPolicy executionPolicy =
                settings.resolvedExecutionPolicy(Clock.systemUTC().instant());

        try (docker;
                AgentSessionClient client = new AgentSessionClient(
                        settings.controlPlane(),
                        settings.agentName(),
                        identity.publicKey(),
                        identity.privateKey(),
                        files,
                        hasEngine ? docker : null,
                        null,
                        hasEngine ? docker : null,
                        new ServiceLogStore(
                                settings.dataDirectory().resolve("service-logs"), settings.serviceLogQuotaBytes()),
                        new ServiceStateStore(settings.dataDirectory().resolve("services")),
                        upgradeConfig,
                        executionPolicy)) {
            while (!Thread.currentThread().isInterrupted()) {
                if (!enroll(client, identity, policy)) {
                    return;
                }
                HelloAck ack = open(client, policy);
                if (ack == null) {
                    return;
                }
                LOG.log(
                        Level.INFO,
                        () -> "session accepted for " + settings.agentName() + " as agent " + ack.credentialId());
                runSession(client, ack);
                LOG.log(Level.WARNING, "session ended; reconnecting");
            }
        }
    }

    /**
     * Drives enrollment until the shell is accepted, paused or interrupted.
     *
     * @return true when enrollment is done, false when the daemon should stop
     */
    private boolean enroll(AgentSessionClient client, AgentKeyStore.AgentIdentity identity, ReconnectPolicy policy) {
        while (!Thread.currentThread().isInterrupted()) {
            // Checked every round, not once at boot: a machine whose control plane was not reachable yet may
            // still have to spend its code, while one that already did has a marker and pays a file stat.
            // A 503 or a dead port is not a reason to exit: retry the enrollment itself with backoff,
            // instead of walking into a handshake that would be refused for a key nobody registered.
            AgentEnrollment.Outcome enrollment = AgentEnrollment.ensureEnrolled(settings, identity);
            if (enrollment == AgentEnrollment.Outcome.FATAL) {
                return false;
            }
            if (enrollment == AgentEnrollment.Outcome.RECONCILE) {
                enrollment =
                        AgentEnrollment.reconcile(client, settings.dataDirectory(), identity, settings.agentName());
            }
            if (enrollment == AgentEnrollment.Outcome.FATAL) {
                return false;
            }
            if (enrollment == AgentEnrollment.Outcome.RETRY) {
                Duration delay = policy.nextDelay();
                LOG.log(
                        Level.WARNING,
                        () -> "enrollment is not done; trying again in " + delay.toMillis() + " ms for "
                                + settings.agentName());
                if (!pause(delay)) {
                    return false;
                }
                continue;
            }
            return true;
        }
        return false;
    }

    private void runSession(AgentSessionClient client, HelloAck ack) {
        ScheduledExecutorService beats = beatScheduler();
        Instant episodeStartedAt = Instant.now();
        long interval = ack.heartbeatIntervalMillis();
        beats.scheduleAtFixedRate(() -> beat(client, episodeStartedAt), interval, interval, TimeUnit.MILLISECONDS);
        HostMetricsSampler sampler = new HostMetricsSampler(settings.dataDirectory());
        beats.scheduleAtFixedRate(() -> sample(client, sampler), 0, 30, TimeUnit.SECONDS);
        try {
            client.awaitSessionEnd();
        } finally {
            beats.shutdownNow();
        }
    }

    /**
     * Whether this machine will advertise the docker capability, asked once per process before the first
     * handshake.
     *
     * <p>Every failure is "no": an agent on a machine without Docker still has to start and still has to be
     * useful, so the probe may cost the startup a few seconds but may never cost the session. The message is
     * logged without the cause because {@code DOCKER_HOST} can carry credentials.
     *
     * <p>Known edge, recorded in {@code the public API contract}: the answer is fixed for the life of the
     * process, so an engine started after the agent needs an agent restart before it is advertised. The move to a
     * per-session probe did not ship with M6-1..M6-3 and has no slice of its own today; until it does, this
     * sentence is the accurate one and the document says the same.
     */
    static boolean dockerAvailable(DockerDaemon docker) {
        try {
            DockerDaemon.Version version = docker.version();
            LOG.log(
                    Level.INFO,
                    () -> "docker engine " + version.engineVersion() + " reports api " + version.apiVersion()
                            + " on this machine");
            return true;
        } catch (RuntimeException e) {
            LOG.log(Level.INFO, () -> "docker is not available on this machine: " + e.getMessage());
            return false;
        }
    }

    /**
     * The interval is the control plane's, taken from HELLO_ACK, not the agent's: an operator widening
     * it to cut write load has to change one number, not redeploy every machine.
     */
    private void beat(AgentSessionClient client, Instant episodeStartedAt) {
        try {
            client.heartbeat(Duration.between(episodeStartedAt, Instant.now()).toMillis());
        } catch (RuntimeException e) {
            // The session is on its way out and the daemon is already waiting for that. Letting the
            // exception escape would silently cancel every later beat, which would freeze this agent's
            // last-seen timestamp while it is still connected and working.
            LOG.log(Level.DEBUG, "heartbeat failed; waiting for the session to end", e);
            return;
        }
        try {
            // The report rides the beat rather than a timer of its own: it says what the machine is running
            // at the same cadence the control plane already watches this machine at, and an empty list is a
            // report the platform can rely on rather than silence it has to interpret.
            client.stageActivity();
        } catch (RuntimeException e) {
            LOG.log(Level.DEBUG, "stage activity report failed; the next beat repeats it", e);
        }
    }

    private void sample(AgentSessionClient client, HostMetricsSampler sampler) {
        try {
            client.nodeMetrics(sampler.sample());
        } catch (RuntimeException e) {
            // The session is ending or the transport refused the frame; the heartbeat's own retry path owns
            // the session, and a sampling failure must not cancel the sampler for every later interval.
            LOG.log(Level.DEBUG, "node metrics sample failed", e);
        }
    }

    private static ScheduledExecutorService beatScheduler() {
        return Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("lightningpom-heartbeat").daemon().factory());
    }

    /** @return false when the wait was interrupted and the daemon should stop. */
    private static boolean pause(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private HelloAck open(AgentSessionClient client, ReconnectPolicy policy) {
        try {
            return client.connect(settings.attemptTimeout(), Integer.MAX_VALUE, policy);
        } catch (IllegalStateException e) {
            if (Thread.currentThread().isInterrupted()) {
                LOG.log(Level.INFO, "shutting down");
                return null;
            }
            throw e;
        }
    }

    private AgentKeyStore.AgentIdentity loadIdentity() {
        try {
            return new AgentKeyStore(settings.dataDirectory()).loadOrGenerate();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open the identity store at " + settings.dataDirectory(), e);
        }
    }

    /**
     * The self-upgrade config (M15-10), or null when no local anchor is configured — then the agent never
     * advertises {@code agent.upgrade}. The exit hook is a clean exit 0: the helper is already detached, and a
     * non-zero exit would make a supervisor restart the old version into the middle of the swap.
     */
    private static UpgradeConfig upgradeConfig(AgentSettings settings) {
        if (settings.upgradePublicKey() == null) {
            return null;
        }
        UpgradeTrust trust;
        try {
            trust = UpgradeTrust.parse(settings.upgradePublicKey());
        } catch (IllegalArgumentException unusable) {
            // One wrong character in the key used to take the whole agent down at boot. The machine's
            // ordinary job does not depend on self-upgrade, so the capability is switched off and the
            // log says why - an agent that connects and serves is worth more than one that refuses to run.
            LOG.log(Level.WARNING, "the upgrade public key is not usable; self-upgrade is off", unusable);
            return null;
        }
        Path appHome = null;
        try {
            Path jar = Path.of(AgentDaemon.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI());
            appHome = UpgradeConfig.appHomeFromJar(jar);
        } catch (URISyntaxException | RuntimeException e) {
            LOG.log(Level.WARNING, "cannot locate the install root; self-upgrade is off", e);
        }
        return new UpgradeConfig(
                trust,
                settings.serviceManager(),
                settings.serviceManagerPrefix(),
                AgentSessionClient.agentVersion(),
                settings.allowDowngrade(),
                settings.dataDirectory(),
                appHome,
                () -> System.exit(0));
    }
}
