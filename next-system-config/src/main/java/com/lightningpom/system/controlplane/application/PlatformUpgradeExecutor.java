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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.InstalledVersion;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.core.system.RestartHook;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.system.controlplane.application.UpgradeJobService.JobView;
import com.lightningpom.system.core.system.UpgradePackage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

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

    private final ReleaseChannel channel;
    private final ReleasePackageStore packages;
    private final UpgradeJobService jobs;
    private final RestartHook restart;
    private final BackupHook backup;
    private final boolean requireBackup;
    private final PublicKey trust;
    private final PlatformUpgradeInstallation installation;
    private final Duration healthWindow;
    /**
     * The install driver, carrying the request MDC into the worker through the shared executor. One permit:
     * {@link #inFlight} already refuses a second upgrade, so the cap exists to keep that guarantee even if
     * the guard is ever relaxed.
     */
    private final BoundedContextExecutor executor = new BoundedContextExecutor(
            Executors.newThreadPerTaskExecutor(
                    Thread.ofVirtual().name("platform-upgrade-", 0).factory()),
            1);

    /** One swap of {@code current} at a time; two upgrades racing would each roll the other's pointer back. */
    private final AtomicBoolean inFlight = new AtomicBoolean(false);

    private final Clock clock;

    /**
     * The operator's answer to "this target is older than what is running". Absent means refuse; present
     * means they asserted the downgrade knowingly and echoed the running version back as confirmation.
     */
    public record DowngradeConfirmation(boolean force, String confirmCurrentVersion) {

        public static DowngradeConfirmation none() {
            return new DowngradeConfirmation(false, "");
        }
    }

    private final AuditRecorder audit;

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
            Clock clock,
            AuditRecorder audit) {
        this.channel = channel;
        this.packages = packages;
        this.jobs = jobs;
        this.restart = restart;
        this.backup = backup;
        this.requireBackup = requireBackup;
        this.trust = trust;
        this.installation = new PlatformUpgradeInstallation(installRoot, clock);
        this.healthWindow = healthWindow;
        this.clock = clock;
        this.audit = audit;
    }

    /**
     * Opens the job and hands the install to a worker, answering with the job the console then polls.
     *
     * <p>Reading the release source stays on the request thread: it is one bounded GET, and refusing there
     * means no job was opened for an install that cannot happen. Everything that moves bytes is off-thread.
     */
    public JobView start(Principal caller) {
        return start(caller, DowngradeConfirmation.none());
    }

    /**
     * With the downgrade answer attached. A target older than the running version is refused unless the
     * caller is a platform administrator, asserts {@code force}, echoes the running version back, and the
     * staged package passes the migration-inventory check - an old binary against a newer schema is its own
     * risk class and the swap must not proceed on a bare click.
     */
    public JobView start(Principal caller, DowngradeConfirmation confirmation) {
        ReleaseInfo release = newest();
        String current = currentVersion();
        boolean downgrade = AgentVersions.isValid(current)
                && AgentVersions.isValid(release.version())
                && AgentVersions.compare(release.version(), current) < 0;
        if (downgrade && !confirmation.force()) {
            throw new IllegalStateException(
                    "the channel's newest release " + release.version() + " is older than the running " + current);
        }
        if (downgrade) {
            PermissionContext.Context context = PermissionContext.currentContext();
            if (context.state() != PermissionContext.ContextState.BOUND
                    || !context.snapshot().platformAdmin()) {
                throw new AuthorizationException(
                        "a downgrade is a platform-administrator decision with a second confirmation");
            }
            if (!current.equals(confirmation.confirmCurrentVersion())) {
                throw new IllegalStateException(
                        "the confirmation does not echo the running version " + current + "; refusing");
            }
            audit.append(new AuditEvent(
                    UUID.randomUUID(),
                    caller.tenant(),
                    caller.id(),
                    "platform.upgrade.downgrade.forced",
                    "platform:" + release.version(),
                    AuditDetails.of("from", current, "to", release.version()),
                    clock.instant()));
            LOG.log(
                    System.Logger.Level.WARNING,
                    "forced platform downgrade requested by " + caller.id() + ": " + current + " -> "
                            + release.version());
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
            return Failures.rethrow(refused);
        }
        try {
            executor.execute(PermissionContext.legacyTask(
                    "background.platformUpgradeExecutor.drive", () -> drive(job, release)));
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
            Path staging = installation.staging(job.id());
            Path archive = installation.archive(staging, release.packageName());
            target = installation.target(release.version());
            jobs.advance(uuid(job), UpgradeStage.DOWNLOADING, 20, "downloading " + release.packageName());
            Files.createDirectories(staging);
            packages.download(release.downloadUrl(), archive);
            Path signature = installation.signature(staging, release.packageName());
            PlatformUpgradePackageCheck.downloadSignature(packages, release, signature);

            jobs.advance(uuid(job), UpgradeStage.VERIFYING, 55, "verifying signature");
            String expectedDigest =
                    PlatformUpgradePackageCheck.expectedDigest(packages, release, staging, installation);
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

            if (PlatformUpgradeSchemaCheck.isDowngrade(job, release)) {
                // Forced downgrades only: the old binary meets a database whose newest migration it has never
                // seen. Comparing inventories is the cheapest honest check - an empty staged inventory means
                // we cannot vouch for compatibility and the swap must not happen.
                PlatformUpgradeSchemaCheck.requireSchemaCompatibleForDowngrade(target);
            }

            // The backup is the last thing before the pointer moves, and it is why the rollback past this point
            // is possible at all: a contract-half migration the new release carries cannot be undone by
            // swapping the pointer back.
            jobs.advance(uuid(job), UpgradeStage.APPLYING, 78, "taking the pre-upgrade backup");
            String backupNote = takeBackup(release);

            jobs.advance(uuid(job), UpgradeStage.SWAPPING, 85, backupNote + "; switching the current pointer");
            String previous = installation.readCurrent();
            installation.writeCurrent(release.version());
            swapped = true;
            installation.writeResult(job, previous, backupNote);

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
                String previous = installation.readResultPreviousPointer();
                if (previous != null && !previous.isBlank()) {
                    installation.writeCurrent(previous);
                }
            }
            if (targetCreated) {
                PlatformUpgradeInstallation.deleteTree(target);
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

    private String currentVersion() {
        return InstalledVersion.current(PlatformUpgradeExecutor.class, VERSIONED_JAR, VERSION_FALLBACK);
    }

    private static UUID uuid(JobView job) {
        return UUID.fromString(job.id());
    }
}
