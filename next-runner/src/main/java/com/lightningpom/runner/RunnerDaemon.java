package com.lightningpom.runner;

import com.lightningpom.agent.AgentEnrollment;
import com.lightningpom.agent.docker.LocalDockerDaemon;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.ReconnectPolicy;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The build runner's whole job: hold one identity, keep one outbound session open, answer its heartbeat,
 * run the one build the control plane opens, and come back with backoff when the session ends. The
 * build-session frames (M7-4) are served by the {@link SystemBuildDaemon} this daemon wires into the
 * session; the artifact tree that tree leaves behind is exposed as a serve-only file root (M7-8), so a
 * release can pull it after the session that built it is long gone.
 *
 * <p>Reconnecting is not a re-enrollment, exactly as with the agent: identity is the key pair in the data
 * directory, so the control plane resolves the same runner row each time an episode begins.
 */
public final class RunnerDaemon {

    private static final Logger LOG = System.getLogger("lightningpom.runner");

    /** What this build calls itself in HELLO and in its enrollment request. */
    public static final String RUNNER_VERSION = "1.0.0";

    private final RunnerSettings settings;

    public RunnerDaemon(RunnerSettings settings) {
        this.settings = settings;
    }

    public void run() {
        AgentKeyStore.AgentIdentity identity = loadIdentity();
        ReconnectPolicy policy = ReconnectPolicy.standard();

        // One serve-only file root: a runner's frame surface is the build session plus the artifact tree,
        // and the capability is what a HELLO advertises rather than what a binary contains. The engine is
        // probed once here, the same rule the agent follows: only a machine whose engine answered advertises
        // build.docker, and a runner without Docker keeps serving shell builds instead of refusing to start.
        boolean svn = probeSvn();
        if (!svn) {
            LOG.log(Level.INFO, "no usable system svn on this runner; SVN builds will answer SVN_UNAVAILABLE");
        }
        LocalDockerDaemon engine = new LocalDockerDaemon();
        DockerBuildDaemon docker = null;
        try {
            engine.version();
            docker = engine;
        } catch (DockerUnavailableException e) {
            LOG.log(
                    Level.INFO,
                    () -> "no docker engine on this runner; container builds will answer DOCKER_UNAVAILABLE ("
                            + e.getMessage() + ")");
            engine.close();
        }
        // The build root lives under the data directory: one workspace per configuration and build number,
        // cleared before every clone. Collected artifacts live beside it and are the one tree this process
        // exposes to a pull - a release reads them long after the build session ended, and the workspace
        // (which holds the cloned source) is deliberately not exposed.
        FileRoots artifacts = FileRoots.parse(
                BuildArtifacts.ROOT_ID + "="
                        + settings.dataDirectory()
                                .resolve("artifacts")
                                .toAbsolutePath()
                                .normalize(),
                FileRoots.DEFAULT_MAX_FILE_BYTES);
        try (AgentSessionClient client = new AgentSessionClient(
                settings.controlPlane(),
                settings.runnerName(),
                identity.publicKey(),
                identity.privateKey(),
                AgentFileRoles.serving(artifacts, settings.dataDirectory()),
                null,
                new SystemBuildDaemon(settings.dataDirectory().resolve("build"), docker, "svn", svn))) {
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
                        () -> "session accepted for " + settings.runnerName() + " as runner " + ack.credentialId());
                runSession(client, ack);
                LOG.log(Level.WARNING, "session ended; reconnecting");
            }
        } finally {
            if (docker != null) {
                engine.close();
            }
        }
    }

    /** Drives enrollment until the runner is accepted, paused or interrupted; false means stop. */
    private boolean enroll(AgentSessionClient client, AgentKeyStore.AgentIdentity identity, ReconnectPolicy policy) {
        while (!Thread.currentThread().isInterrupted()) {
            AgentEnrollment.Outcome enrollment = AgentEnrollment.ensureRunnerEnrolled(
                    settings.controlPlane(),
                    settings.dataDirectory(),
                    settings.enrollmentCode(),
                    identity,
                    RUNNER_VERSION,
                    settings.runnerName());
            if (enrollment == AgentEnrollment.Outcome.FATAL) {
                return false;
            }
            if (enrollment == AgentEnrollment.Outcome.RECONCILE) {
                enrollment =
                        AgentEnrollment.reconcile(client, settings.dataDirectory(), identity, settings.runnerName());
            }
            if (enrollment == AgentEnrollment.Outcome.FATAL) {
                return false;
            }
            if (enrollment == AgentEnrollment.Outcome.RETRY) {
                Duration delay = policy.nextDelay();
                LOG.log(
                        Level.WARNING,
                        () -> "enrollment is not done; trying again in " + delay.toMillis() + " ms for "
                                + settings.runnerName());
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
        try {
            client.awaitSessionEnd();
        } finally {
            beats.shutdownNow();
        }
    }

    /** The startup probe behind build.svn: a client that answers --version is the only evidence we advertise. */
    private static boolean probeSvn() {
        try {
            Process probe = new ProcessBuilder("svn", "--version", "--quiet")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = probe.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                probe.destroyForcibly();
                return false;
            }
            return probe.exitValue() == 0;
        } catch (IOException _) {
            return false;
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void beat(AgentSessionClient client, Instant episodeStartedAt) {
        try {
            client.heartbeat(Duration.between(episodeStartedAt, Instant.now()).toMillis());
        } catch (RuntimeException e) {
            LOG.log(Level.DEBUG, "heartbeat failed; waiting for the session to end", e);
        }
    }

    private static ScheduledExecutorService beatScheduler() {
        return Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .name("lightningpom-runner-heartbeat")
                .daemon(true)
                .factory());
    }

    /** @return false when the wait was interrupted and the daemon should stop. */
    private static boolean pause(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException _) {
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
}
