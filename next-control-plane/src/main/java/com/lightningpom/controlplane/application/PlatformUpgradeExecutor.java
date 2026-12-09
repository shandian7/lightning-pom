package com.lightningpom.controlplane.application;

import com.lightningpom.controlplane.application.UpgradeJobService.JobView;
import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.InstalledVersion;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.core.system.ReleasePackageStore;
import com.lightningpom.core.system.RestartHook;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradePackage;
import com.lightningpom.core.system.UpgradeStage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.Comparator;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The platform's own upgrade executor (upgrade centre P2) - the one component that touches a running control
 * plane. It walks a job through the stages the {@code upgrade_job} table names, and its contract is the one
 * the design states: verify before anything lands, the {@code current} pointer is the only switch, and the
 * result is declared by the process that comes back.
 *
 * <p>Failure at any point before the swap leaves the installation exactly as it was. Failure after the swap
 * rolls the pointer back and restarts; the old release directory is never overwritten, which is what makes
 * that rollback possible.
 *
 * <p>The install runs off the request thread because it ends by restarting this process: a caller that waited
 * for the answer would be waiting on a response that can never be delivered. {@link #start} answers with the
 * job it just opened and the console reads the rest by polling it.
 */
public final class PlatformUpgradeExecutor implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(PlatformUpgradeExecutor.class.getName());
    private static final Pattern VERSIONED_JAR = Pattern.compile("next-control-plane-(.+?)(?:-exec)?\\.jar");
    private static final String VERSION_FALLBACK = "dev";
    private static final String STAGING = "run/upgrade-staging";
    private static final String RESULT = "run/upgrade-result.json";
    private static final String CURRENT = "current";
    /** A digest sidecar is one short line; anything larger is not one and must not be read into a string. */
    private static final long MAX_DIGEST_BYTES = 4096;

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");

    private final ReleaseChannel channel;
    private final ReleasePackageStore packages;
    private final UpgradeJobService jobs;
    private final RestartHook restart;
    private final BackupHook backup;
    private final boolean requireBackup;
    private final PublicKey trust;
    private final Path installRoot;
    private final Duration healthWindow;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("platform-upgrade-", 0).factory());

    /** One swap of {@code current} at a time; two upgrades racing would each roll the other's pointer back. */
    private final AtomicBoolean inFlight = new AtomicBoolean(false);

    private final Clock clock;

    public PlatformUpgradeExecutor(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            UpgradeJobService jobs,
            RestartHook restart,
            BackupHook backup,
            boolean requireBackup,
            PublicKey trust,
            Path installRoot,
            Duration healthWindow,
            Clock clock) {
        this.channel = channel;
        this.packages = packages;
        this.jobs = jobs;
        this.restart = restart;
        this.backup = backup;
        this.requireBackup = requireBackup;
        this.trust = trust;
        this.installRoot = installRoot;
        this.healthWindow = healthWindow;
        this.clock = clock;
    }

    /**
     * Opens the job and hands the install to a worker, answering with the job the console then polls.
     *
     * <p>Reading the release source stays on the request thread: it is one bounded GET, and refusing there
     * means no job was opened for an install that cannot happen. Everything that moves bytes is off-thread.
     */
    public JobView start(Principal caller) {
        ReleaseInfo release = newest();
        String current = currentVersion();
        if (AgentVersions.isValid(current)
                && AgentVersions.isValid(release.version())
                && AgentVersions.compare(release.version(), current) < 0) {
            throw new IllegalStateException(
                    "the channel's newest release " + release.version() + " is older than the running " + current);
        }
        if (!inFlight.compareAndSet(false, true)) {
            throw new IllegalStateException("a platform upgrade is already running");
        }
        JobView job;
        try {
            job = jobs.startPlatform(
                    caller, currentVersion(), release.version(), release.packageName(), release.sha256());
        } catch (RuntimeException refused) {
            inFlight.set(false);
            throw refused;
        }
        try {
            executor.execute(() -> drive(job, release));
        } catch (RejectedExecutionException _) {
            // The job was opened before the caller heard the answer; a worker that will never run must not
            // leave it in flight.
            inFlight.set(false);
            jobs.advance(uuid(job), UpgradeStage.FAILED, 100, "the platform is shutting down");
        }
        return job;
    }

    /** Ends the worker when the application context closes; an install in flight dies with the process. */
    @Override
    public void close() {
        executor.shutdownNow();
    }

    private ReleaseInfo newest() {
        try {
            return channel.latest("platform").orElseThrow(() -> new IllegalStateException("no platform release"));
        } catch (ReleaseChannelException | NoSuchElementException refused) {
            throw new IllegalStateException("the release source could not be read: " + refused.getMessage(), refused);
        }
    }

    private void drive(JobView job, ReleaseInfo release) {
        try {
            run(job, release);
        } catch (RuntimeException refused) {
            // The stage the rollback wrote is the answer; there is no caller left to receive a throw.
            LOG.log(System.Logger.Level.WARNING, "the platform upgrade did not complete: " + refused.getMessage());
        } finally {
            inFlight.set(false);
        }
    }

    /**
     * The whole install, synchronously, to completion or to a rollback. Package-private so a test drives the
     * stage machine without racing a background thread.
     */
    JobView run(JobView job, ReleaseInfo release) {
        Path target = null;
        boolean targetCreated = false;
        boolean swapped = false;
        try {
            Path staging = contained(installRoot.resolve(STAGING).resolve(job.id()));
            Path archive = contained(staging.resolve(release.packageName()));
            target = contained(installRoot.resolve("releases").resolve(release.version()));
            jobs.advance(uuid(job), UpgradeStage.DOWNLOADING, 20, "downloading " + release.packageName());
            Files.createDirectories(staging);
            packages.download(release.downloadUrl(), archive);
            Path signature = contained(staging.resolve(release.packageName() + ".sig"));
            downloadSignature(release, signature);

            jobs.advance(uuid(job), UpgradeStage.VERIFYING, 55, "verifying signature");
            String expectedDigest = expectedDigest(release, staging);
            if (!expectedDigest.isEmpty() && !UpgradePackage.sha256(archive).equalsIgnoreCase(expectedDigest)) {
                throw new IllegalStateException("sha256 mismatch");
            }
            if (trust == null || !UpgradePackage.verify(archive, Files.readAllBytes(signature), trust)) {
                throw new IllegalStateException("signature was refused");
            }

            jobs.advance(uuid(job), UpgradeStage.STAGED, 70, "unpacking");
            if (Files.exists(target)) {
                throw new IllegalStateException("release " + release.version() + " is already installed");
            }
            targetCreated = true;
            packages.unpack(archive, target);

            // The backup is the last thing before the pointer moves, and it is why the rollback past this point
            // is possible at all: a contract-half migration the new release carries cannot be undone by
            // swapping the pointer back.
            jobs.advance(uuid(job), UpgradeStage.APPLYING, 78, "taking the pre-upgrade backup");
            String backupNote = takeBackup(release);

            jobs.advance(uuid(job), UpgradeStage.SWAPPING, 85, backupNote + "; switching the current pointer");
            String previous = readCurrent();
            writeCurrent(release.version());
            swapped = true;
            writeResult(job, previous, backupNote);

            jobs.advance(uuid(job), UpgradeStage.HEALTH_CHECK, 95, "waiting for the new process");
            if (!restart.restart("upgrade " + release.version())) {
                throw new IllegalStateException("the restart was not requested by the deployment");
            }
            return awaitOutcome(uuid(job));
        } catch (RuntimeException | IOException refused) {
            rollback(job, target, targetCreated, swapped, refused.getMessage());
            throw new IllegalStateException("the upgrade failed and was rolled back: " + refused.getMessage(), refused);
        }
    }

    /**
     * Asks the deployment for the backup this upgrade would be rolled back from.
     *
     * <p>Three answers, and the middle one is the whole point of the port: an artifact means the release may
     * proceed; no artifact means this deployment has no backup step, which is refused unless it said so
     * explicitly; an exception means the step ran and failed, which is also a refusal - carrying on past a
     * failed backup is how a rollback plan becomes decoration.
     */
    private String takeBackup(ReleaseInfo release) {
        Optional<String> artifact;
        try {
            artifact = backup.backup("platform upgrade to " + release.version());
        } catch (RuntimeException refused) {
            throw new IllegalStateException("the pre-upgrade backup failed: " + refused.getMessage(), refused);
        }
        if (artifact.isPresent()) {
            return "backup taken: " + artifact.get();
        }
        if (requireBackup) {
            throw new IllegalStateException("no pre-upgrade backup step is configured"
                    + " (lightningpom.upgrade.backup-command), and this deployment requires one before it swaps"
                    + " the pointer; set the command, or set lightningpom.upgrade.require-backup=false to accept"
                    + " that a failed upgrade cannot be undone past the swap");
        }
        return "no backup taken (lightningpom.upgrade.require-backup=false)";
    }

    /** Waits for the new process to declare the outcome; a silent window is a rollback, not a success. */
    private JobView awaitOutcome(UUID jobId) {
        long deadline = System.nanoTime() + healthWindow.toNanos();
        while (System.nanoTime() < deadline) {
            UpgradeJobStore.UpgradeJob job = jobs.job(jobId);
            if (job != null && job.stage() == UpgradeStage.SUCCEEDED) {
                return jobs.view(jobId);
            }
            if (job != null && job.stage() == UpgradeStage.FAILED) {
                throw new IllegalStateException("the new process reported failure");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new IllegalStateException("the new process did not report within " + healthWindow);
    }

    /**
     * Puts the installation back. A failure before the swap restarts nothing: the pointer never moved, and
     * bouncing a healthy control plane because a download was corrupt is an outage nobody asked for.
     */
    private void rollback(JobView job, Path target, boolean targetCreated, boolean swapped, String why) {
        try {
            if (swapped) {
                String previous = readResultPreviousPointer();
                if (previous != null && !previous.isBlank()) {
                    writeCurrent(previous);
                }
            }
            if (targetCreated) {
                deleteTree(target);
            }
            if (swapped) {
                restart.restart("rollback of " + job.id());
            }
            jobs.advance(
                    UUID.fromString(job.id()),
                    UpgradeStage.ROLLED_BACK,
                    100,
                    // The reason travels with the refusal: the progress card is the only place an operator
                    // learns why the upgrade stopped, and "refused" alone sends them to the logs to guess.
                    swapped ? "rolled back: " + why : "refused before the pointer moved: " + why);
        } catch (RuntimeException | IOException rollbackRefused) {
            jobs.advance(
                    UUID.fromString(job.id()),
                    UpgradeStage.FAILED,
                    100,
                    "rollback failed: " + rollbackRefused.getMessage());
        }
    }

    private void downloadSignature(ReleaseInfo release, Path target) {
        // Every channel keeps the signature beside the package as `<packageName>.sig`.
        packages.download(release.downloadUrl() + ".sig", target);
    }

    /**
     * The digest the package claims. The local directory computes it while listing, so its metadata always
     * carries one; a remote channel (Gitee's release JSON has no sha256 field) does not, and the release then
     * publishes the same value as {@code <packageName>.sha256} beside the signature.
     *
     * <p>A missing sidecar is not a failure - the Ed25519 signature is the mandatory check - but a malformed
     * one is: silently ignoring it would turn a corrupted publication into a skipped check.
     */
    private String expectedDigest(ReleaseInfo release, Path staging) throws IOException {
        String declared = release.sha256() == null ? "" : release.sha256().trim();
        if (!declared.isEmpty()) {
            return declared;
        }
        Path sidecar = contained(staging.resolve(release.packageName() + ".sha256"));
        if (!packages.downloadIfPresent(release.downloadUrl() + ".sha256", sidecar)) {
            return "";
        }
        if (!Files.isRegularFile(sidecar) || Files.size(sidecar) > MAX_DIGEST_BYTES) {
            throw new IllegalStateException("the package's .sha256 is not a bounded digest file");
        }
        String text = Files.readString(sidecar).trim();
        String digest = text.isEmpty() ? "" : text.split("\\s+", 2)[0];
        if (!SHA256_HEX.matcher(digest).matches()) {
            throw new IllegalStateException("the package's .sha256 does not carry a SHA-256 digest");
        }
        return digest;
    }

    private String currentVersion() {
        return InstalledVersion.current(PlatformUpgradeExecutor.class, VERSIONED_JAR, VERSION_FALLBACK);
    }

    private String readCurrent() {
        try {
            Path pointer = installRoot.resolve(CURRENT);
            return Files.isRegularFile(pointer) ? Files.readString(pointer).trim() : "";
        } catch (IOException _) {
            return "";
        }
    }

    private void writeCurrent(String version) throws IOException {
        Path pointer = installRoot.resolve(CURRENT);
        Files.createDirectories(pointer.getParent());
        Path temp = pointer.resolveSibling(CURRENT + ".tmp");
        Files.writeString(temp, version + "\n");
        Files.move(temp, pointer, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Writes what the process that comes back needs: which job this was, what the pointer said before, and which
     * backup the upgrade was taken against. The backup travels with the result because the finished job is where
     * an operator looks when something goes wrong later - "the new process is up" alone does not tell them which
     * dump to restore.
     */
    private void writeResult(JobView job, String previous, String backupNote) throws IOException {
        Path file = installRoot.resolve(RESULT);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "{\"id\":\"" + job.id() + "\",\"from\":\"" + job.fromVersion() + "\",\"to\":\"" + job.toVersion()
                        + "\",\"previous\":\"" + previous + "\",\"backup\":\"" + escape(backupNote)
                        + "\",\"at\":\"" + clock.instant() + "\"}");
    }

    /** The backup note is deployment text (a path a command printed), so it cannot break the result document. */
    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String readResultPreviousPointer() {
        try {
            String body = Files.readString(installRoot.resolve(RESULT));
            Matcher matcher =
                    Pattern.compile("\"previous\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException _) {
            return null;
        }
    }

    /**
     * Confines a path built out of release metadata to the installation. The version and the package name
     * arrive from the release source, and the version grammar accepts an arbitrary qualifier, so neither is a
     * safe path component on its own - {@code 1.0.0-../../../../x} parses as a version and climbs out of
     * {@code releases/}. {@link ReleaseFetcher}'s unpack already refuses an entry that escapes its
     * destination; this is the same guard on the destination itself.
     */
    private Path contained(Path candidate) {
        Path root = installRoot.toAbsolutePath().normalize();
        Path resolved = candidate.toAbsolutePath().normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalStateException("the release source named a path outside the installation");
        }
        return resolved;
    }

    /** Removes an unpacked release. A directory is not deleted by {@code deleteIfExists}, which is why this walks. */
    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(root)) {
            for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static UUID uuid(JobView job) {
        return UUID.fromString(job.id());
    }
}
