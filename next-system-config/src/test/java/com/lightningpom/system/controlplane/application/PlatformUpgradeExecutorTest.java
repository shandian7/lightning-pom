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

import static com.lightningpom.system.controlplane.application.UpgradeJobService.JobView;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.core.system.RestartHook;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.system.core.system.UpgradePackage;
import com.lightningpom.system.core.usecase.RecordingAudit;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The one component that touches a running control plane: what it verifies before anything lands, what the
 * {@code current} pointer says afterwards, and what it reports when the install does not survive.
 *
 * <p>The stage machine is driven through the package-private {@link PlatformUpgradeExecutor#run} so these
 * assertions do not race a worker thread; the two {@code start} tests are the ones about the thread.
 */
class PlatformUpgradeExecutorTest {

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final Principal ADMIN = new Principal(ADMIN_ID.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final byte[] PACKAGE = "lightningpom-control-plane-package".getBytes(StandardCharsets.UTF_8);
    private static final String OLD = "1.0.0";
    private static final String NEW = "2.0.0";

    private World world;

    @AfterEach
    void close() {
        if (world != null) {
            world.executor.close();
        }
    }

    @Test
    void aVerifiedPackageSwapsThePointerAndTheNewProcessDeclaresSuccess(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);

        JobView settled = world.executor.run(world.opened(NEW), world.channel.release);

        assertEquals(UpgradeStage.SUCCEEDED.name(), settled.stage());
        assertEquals(NEW, world.readCurrent(), "the pointer is the only switch, and it moved");
        assertTrue(Files.isDirectory(world.root.resolve("releases").resolve(NEW)));
        assertTrue(
                Files.readString(world.root.resolve("run/upgrade-result.json"))
                        .contains("\"previous\":\"" + OLD + "\""),
                "the process that comes back needs to know what to fall back to");
        assertEquals(List.of("upgrade " + NEW), world.restart.reasons);
    }

    /** A corrupt download never moved the pointer, so it must not bounce a healthy control plane either. */
    @Test
    void aDigestMismatchBeforeTheSwapRollsBackWithoutRestarting(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.release(NEW, UpgradePackage.sha256("other".getBytes(StandardCharsets.UTF_8)));
        world.serveSigned(world.channel.release, PACKAGE);

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent(), "the pointer never moved");
        assertTrue(world.restart.reasons.isEmpty(), "nothing changed, so nothing is restarted");
        assertEquals(
                UpgradeStage.ROLLED_BACK,
                world.stage(),
                "a refusal before the swap is a rollback, not a failure of the installation");
        assertTrue(
                world.jobs.only().detail().startsWith("refused before the pointer moved"),
                "a refusal before the swap is reported as one: "
                        + world.jobs.only().detail());
        assertTrue(
                world.jobs.only().detail().contains("sha256 mismatch"),
                "and it carries the reason, which is the only place an operator reads it");
    }

    @Test
    void aSignatureTheTrustAnchorRefusesRollsBack(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.release(NEW, UpgradePackage.sha256(PACKAGE));
        // A fresh key pair: the bytes are the bytes, but nobody this installation trusts signed them.
        world.serve(world.channel.release, PACKAGE, sign(keyPair(), PACKAGE));

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent());
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
        assertFalse(Files.exists(world.root.resolve("releases").resolve(NEW)));
    }

    /**
     * A channel whose release metadata carries no digest (Gitee's assets have no sha256 field) uses the
     * {@code .sha256} the release publishes beside the package. This is the branch that used to be dead.
     */
    @Test
    void aRemoteChannelWithoutMetadataUsesThePublishedSidecar(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.release(NEW, "");
        world.serveSigned(world.channel.release, PACKAGE);
        world.serveDigest(world.channel.release, UpgradePackage.sha256(PACKAGE));

        JobView settled = world.executor.run(world.opened(NEW), world.channel.release);

        assertEquals(UpgradeStage.SUCCEEDED.name(), settled.stage());
        assertTrue(
                world.packages.fetched.contains(world.channel.release.downloadUrl() + ".sha256"),
                "the sidecar was served and therefore had to be read: " + world.packages.fetched);
    }

    @Test
    void aSidecarDigestThatDisagreesWithThePackageRollsBack(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.release(NEW, "");
        world.serveSigned(world.channel.release, PACKAGE);
        world.serveDigest(world.channel.release, UpgradePackage.sha256("other".getBytes(StandardCharsets.UTF_8)));

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent(), "the pointer never moved");
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
        assertTrue(
                world.jobs.only().detail().contains("sha256 mismatch"),
                "the sidecar mismatch is named like the metadata one: "
                        + world.jobs.only().detail());
    }

    /** An older release without a sidecar still installs: the signature is the mandatory check. */
    @Test
    void aMissingSidecarLeavesTheSignatureAsTheOnlyCheck(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.release(NEW, "");
        world.serveSigned(world.channel.release, PACKAGE);

        JobView settled = world.executor.run(world.opened(NEW), world.channel.release);

        assertEquals(UpgradeStage.SUCCEEDED.name(), settled.stage());
        assertFalse(
                world.packages.fetched.contains(world.channel.release.downloadUrl() + ".sha256"),
                "nothing was published, so nothing could be read");
    }

    /** No trust anchor means nothing can be verified, so nothing may be installed - it fails closed. */
    @Test
    void aMissingTrustAnchorRefusesThePackage(@TempDir Path dir) throws Exception {
        world = new World(dir, false);
        world.channel.release = world.signedRelease(NEW, PACKAGE);

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent());
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
    }

    /** The old release directory is what makes a rollback possible, so it is never unpacked over. */
    @Test
    void anAlreadyInstalledVersionIsRefusedBeforeItIsUnpacked(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.install(NEW);

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertFalse(world.packages.unpacked, "the existing directory was not touched");
        assertTrue(
                Files.isRegularFile(world.root.resolve("releases").resolve(NEW).resolve("VERSION")),
                "a refused upgrade must preserve the release that was already installed");
        assertEquals(OLD, world.readCurrent());
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
    }

    /**
     * The rollback removes the release it unpacked. {@code deleteIfExists} cannot remove a directory, so a
     * rollback that got this far used to report FAILED with the pointer already back - a successful rollback
     * recorded as a failed one, plus a leftover directory that refuses every retry of the same version.
     */
    @Test
    void aSilentHealthWindowPutsThePointerBackAndRemovesTheNewRelease(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.restart.declaresOutcome = false;

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent(), "the pointer is back on the release that was serving");
        assertFalse(
                Files.exists(world.root.resolve("releases").resolve(NEW)),
                "the unpacked release is gone, so the same version can be retried");
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
    }

    /** A restart the deployment never configured must not be reported as an upgrade that happened. */
    @Test
    void aRestartTheDeploymentDidNotConfigureIsNotClaimedAsSuccess(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.restart.requested = false;

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent());
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
    }

    /**
     * The version arrives from the release source and the grammar accepts an arbitrary qualifier, so
     * {@code 1.0.0-../../../../escaped} parses as a version and climbs out of {@code releases/}. Neither the
     * download nor the rollback may follow it there.
     */
    @Test
    void aVersionThatClimbsOutOfTheInstallationIsRefused(@TempDir Path dir) throws Exception {
        world = new World(dir);
        String escaping = "1.0.0-../../../../escaped";
        world.channel.release = world.release(escaping, UpgradePackage.sha256(PACKAGE));
        world.serveSigned(world.channel.release, PACKAGE);

        assertThrows(
                IllegalStateException.class, () -> world.executor.run(world.opened(escaping), world.channel.release));

        assertFalse(Files.exists(dir.resolve("escaped")), "nothing landed outside the installation");
        assertTrue(
                world.packages.fetched.isEmpty(),
                "the refusal is the path check, not a later stage that happened to fail");
        assertEquals(OLD, world.readCurrent());
        assertEquals(
                UpgradeStage.ROLLED_BACK,
                world.stage(),
                "the job reaches a terminal stage rather than staying in flight forever");
    }

    /**
     * The install ends by restarting this process, so a caller that waited for the outcome would wait on a
     * response that can never be delivered. {@code start} answers with the job it opened and the console polls
     * that job for the rest.
     */
    @Test
    void startAnswersWithTheOpenedJobBeforeTheInstallFinishes(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.packages.hold = new CountDownLatch(1);

        JobView opened = world.executor.start(ADMIN);

        assertEquals(UpgradeStage.PENDING.name(), opened.stage());
        assertTrue(world.restart.reasons.isEmpty(), "the install is still running off the request thread");
        world.packages.hold.countDown();
        assertEquals(UpgradeStage.SUCCEEDED, world.settledStage());
    }

    /** Two upgrades racing would each roll the other's pointer back, so only one may be in flight. */
    @Test
    void aSecondUpgradeWhileOneIsRunningIsRefused(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.packages.hold = new CountDownLatch(1);
        world.executor.start(ADMIN);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> world.executor.start(ADMIN));

        assertTrue(refused.getMessage().contains("already running"), refused.getMessage());
        world.packages.hold.countDown();
        assertEquals(UpgradeStage.SUCCEEDED, world.settledStage());
    }

    /** The job was opened before the caller heard the answer, so a worker that will never run must say so. */
    @Test
    void aStartAfterCloseEndsTheJobInsteadOfLeavingItInFlight(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.executor.close();

        JobView opened = world.executor.start(ADMIN);

        assertEquals(UpgradeStage.FAILED.name(), world.view(opened).stage());
        assertEquals("the platform is shutting down", world.jobs.only().detail());
    }

    /**
     * A forced downgrade still has to prove the old binary can live with this database: a package with no
     * migration inventory is refused rather than assumed compatible.
     */
    @Test
    void aForcedDowngradeRefusesAPackageWithNoMigrationInventory(@TempDir Path dir) throws Exception {
        world = new World(dir);
        ReleaseInfo older = world.signedRelease(OLD, PACKAGE);
        // The fixture pre-installs OLD; this scenario stages it as a fresh downgrade target instead.
        deleteRecursively(world.root.resolve("releases").resolve(OLD));
        JobView job = world.service.startPlatform(ADMIN, NEW, OLD, "lightningpom-control-plane-1.0.0.jar", "");

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> world.executor.run(job, older));

        assertTrue(refused.getMessage().contains("migration inventory"), refused.getMessage());
    }

    /** An inventory that sits below the running build's ceiling names both sides and refuses. */
    @Test
    void aStaleSchemaCeilingNamesBothVersionsAndRefuses(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.packages.writeMigrations = true;
        ReleaseInfo older = world.signedRelease(OLD, PACKAGE);
        // The fixture pre-installs OLD; this scenario stages it as a fresh downgrade target instead.
        deleteRecursively(world.root.resolve("releases").resolve(OLD));
        JobView job = world.service.startPlatform(ADMIN, NEW, OLD, "lightningpom-control-plane-1.0.0.jar", "");

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> world.executor.run(job, older));

        assertTrue(refused.getMessage().contains("schema compatibility refused"), refused.getMessage());
        assertTrue(refused.getMessage().contains("sqlite"), refused.getMessage());
    }

    /** Test-local delete: the release directory is build-shaped input, not user data. */
    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> files = Files.walk(path)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    private static KeyPair keyPair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static byte[] sign(KeyPair pair, byte[] bytes) throws Exception {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(bytes);
        return signer.sign();
    }

    /*
     * P4: the swap is the point of no return. A migration the new release carries cannot be undone by swapping
     * the pointer back, so an upgrade without a backup is an upgrade with no rollback plan - and the three ways
     * that can happen are the three cases below.
     */

    @Test
    void aDeploymentWithoutABackupStepCannotSwapThePointer(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.backups.answer = Optional.empty();

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent(), "the pointer never moved");
        assertTrue(world.restart.reasons.isEmpty(), "nothing changed, so nothing is restarted");
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
        assertTrue(
                world.jobs.only().detail().contains("backup-command"),
                "the operator is told which key is missing, not left to guess: "
                        + world.jobs.only().detail());
    }

    @Test
    void aFailedBackupStopsTheUpgradeBeforeTheSwap(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.backups.fails = new IllegalStateException("mysqldump: access denied");

        assertThrows(IllegalStateException.class, () -> world.executor.run(world.opened(NEW), world.channel.release));

        assertEquals(OLD, world.readCurrent());
        assertTrue(world.restart.reasons.isEmpty());
        assertEquals(UpgradeStage.ROLLED_BACK, world.stage());
        assertTrue(
                world.jobs.only().detail().contains("mysqldump: access denied"),
                "a backup that ran and failed is reported with its own words: "
                        + world.jobs.only().detail());
    }

    @Test
    void theBackupArtifactIsRecordedOnTheJob(@TempDir Path dir) throws Exception {
        world = new World(dir);
        world.channel.release = world.signedRelease(NEW, PACKAGE);

        world.executor.run(world.opened(NEW), world.channel.release);

        assertEquals(List.of("platform upgrade to " + NEW), world.backups.reasons);
        assertTrue(
                Files.readString(world.root.resolve("run/upgrade-result.json"))
                        .contains("/var/backups/lightningpom.sql"),
                "the result the new process reads carries the artifact, so the finished job can name it");
    }

    @Test
    void anOperatorWhoAcceptedTheRiskUpgradesWithoutABackup(@TempDir Path dir) throws Exception {
        world = new World(dir, true, false);
        world.channel.release = world.signedRelease(NEW, PACKAGE);
        world.backups.answer = Optional.empty();

        JobView settled = world.executor.run(world.opened(NEW), world.channel.release);

        assertEquals(UpgradeStage.SUCCEEDED.name(), settled.stage());
        assertEquals(NEW, world.readCurrent());
        assertTrue(
                Files.readString(world.root.resolve("run/upgrade-result.json")).contains("require-backup=false"),
                "the result says out loud that the rollback plan was waived");
    }

    /**
     * The reporter is the only thing that knows the new process came up, and it is also the last place the
     * backup can reach the finished job. Without it the row reads "the new process is up" and an operator
     * asked to restore from the upgrade's backup has to go digging through run files.
     */
    @Test
    void theNewProcessCarriesTheBackupOntoTheFinishedJob(@TempDir Path dir) throws Exception {
        world = new World(dir);
        JobView job = world.service.startPlatform(ADMIN, OLD, NEW, "package.tar.gz", "");
        world.service.advance(UUID.fromString(job.id()), UpgradeStage.HEALTH_CHECK, 95, "waiting");
        Files.createDirectories(world.root.resolve("run"));
        Files.writeString(
                world.root.resolve("run/upgrade-result.json"),
                "{\"id\":\"" + job.id() + "\",\"from\":\"" + OLD + "\",\"to\":\"" + NEW + "\",\"previous\":\"" + OLD
                        + "\",\"backup\":\"backup taken: /var/backups/x.sql\"}");
        world.pointAt(NEW);

        new UpgradeOutcomeReporter(world.jobs, world.service, world.root, Clock.systemUTC()).run(null);

        assertEquals(UpgradeStage.SUCCEEDED.name(), world.jobs.only().stage().name());
        assertTrue(
                world.jobs.only().detail().contains("/var/backups/x.sql"),
                "the finished job names the backup it was taken against: "
                        + world.jobs.only().detail());
    }

    /** A result file without a backup says only what it knows; it does not invent an artifact. */
    @Test
    void aResultWithoutABackupIsReportedWithoutOne(@TempDir Path dir) throws Exception {
        world = new World(dir);
        JobView job = world.service.startPlatform(ADMIN, OLD, NEW, "package.tar.gz", "");
        world.service.advance(UUID.fromString(job.id()), UpgradeStage.HEALTH_CHECK, 95, "waiting");
        Files.createDirectories(world.root.resolve("run"));
        Files.writeString(
                world.root.resolve("run/upgrade-result.json"),
                "{\"id\":\"" + job.id() + "\",\"from\":\"" + OLD + "\",\"to\":\"" + NEW + "\",\"previous\":\"" + OLD
                        + "\"}");
        world.pointAt(NEW);

        new UpgradeOutcomeReporter(world.jobs, world.service, world.root, Clock.systemUTC()).run(null);

        assertEquals("the new process is up", world.jobs.only().detail());
    }

    /** The installation as the delivery lays it out: a {@code current} pointer beside a {@code releases/} tree. */
    private static final class World {
        final Path root;
        final Jobs jobs = new Jobs();
        final Channel channel = new Channel();
        final Packages packages = new Packages();
        final Restart restart = new Restart();
        final Backups backups = new Backups();
        final UpgradeJobService service;
        final PlatformUpgradeExecutor executor;

        /** The release key, which is also this installation's trust anchor unless the test says otherwise. */
        private final KeyPair pair;

        World(Path dir) throws Exception {
            this(dir, true, true);
        }

        /** @param trusted whether the installation carries the release key as its trust anchor */
        World(Path dir, boolean trusted) throws Exception {
            this(dir, trusted, true);
        }

        /** @param requireBackup whether this deployment insists on a pre-upgrade backup before the swap */
        World(Path dir, boolean trusted, boolean requireBackup) throws Exception {
            pair = keyPair();
            root = dir.resolve("install");
            service = new UpgradeJobService(jobs, new Admins(), Clock.systemUTC());
            restart.jobs = jobs;
            restart.service = service;
            executor = new PlatformUpgradeExecutor(
                    channel,
                    packages,
                    service,
                    restart,
                    backups,
                    requireBackup,
                    trusted ? pair.getPublic() : null,
                    root,
                    Duration.ofMillis(300),
                    Clock.systemUTC(),
                    new RecordingAudit());
            install(OLD);
            pointAt(OLD);
        }

        void install(String version) throws IOException {
            Files.createDirectories(root.resolve("releases").resolve(version));
            Files.writeString(root.resolve("releases").resolve(version).resolve("VERSION"), "version " + version);
        }

        void pointAt(String version) throws IOException {
            Files.writeString(root.resolve("current"), version + "\n");
        }

        /** Opens the job the executor walks, the way {@code start} does. */
        JobView opened(String version) {
            return service.startPlatform(ADMIN, OLD, version, "lightningpom-control-plane-" + version + ".tar.gz", "");
        }

        ReleaseInfo release(String version, String sha256) {
            return new ReleaseInfo(
                    "platform",
                    version,
                    "lightningpom-control-plane-" + version + ".tar.gz",
                    sha256,
                    PACKAGE.length,
                    "",
                    "https://release.invalid/" + version + ".tar.gz",
                    "",
                    Instant.EPOCH);
        }

        /** A release whose package and signature are both served, so only the stage under test can fail. */
        ReleaseInfo signedRelease(String version, byte[] bytes) throws Exception {
            ReleaseInfo info = release(version, UpgradePackage.sha256(bytes));
            serve(info, bytes, sign(pair, bytes));
            return info;
        }

        void serve(ReleaseInfo info, byte[] bytes, byte[] signature) {
            packages.served.put(info.downloadUrl(), bytes);
            packages.served.put(info.downloadUrl() + ".sig", signature);
        }

        /** Serves the package with a signature this installation's trust anchor accepts. */
        void serveSigned(ReleaseInfo info, byte[] bytes) throws Exception {
            serve(info, bytes, sign(pair, bytes));
        }

        /** The optional sidecar a remote channel publishes beside the package when its JSON carries no hash. */
        void serveDigest(ReleaseInfo info, String digest) {
            packages.served.put(
                    info.downloadUrl() + ".sha256",
                    (digest + "  " + info.packageName() + "\n").getBytes(StandardCharsets.UTF_8));
        }

        String readCurrent() throws IOException {
            return Files.readString(root.resolve("current")).trim();
        }

        UpgradeStage stage() {
            return jobs.only().stage();
        }

        JobView view(JobView job) {
            return service.view(UUID.fromString(job.id()));
        }

        /** Waits for the worker {@code start} dispatched, which these two tests are the only ones to use. */
        UpgradeStage settledStage() throws InterruptedException {
            for (int attempt = 0; attempt < 200; attempt++) {
                UpgradeStage stage = stage();
                if (!stage.inFlight()) {
                    return stage;
                }
                Thread.sleep(25);
            }
            throw new AssertionError("the upgrade did not settle, still " + stage());
        }
    }

    private static final class Jobs implements UpgradeJobStore {
        final Map<UUID, UpgradeJob> rows = new LinkedHashMap<>();

        @Override
        public UpgradeJob find(UUID id) {
            return rows.get(id);
        }

        @Override
        public List<UpgradeJob> list(String target, String tenantId, int limit) {
            return rows.values().stream()
                    .filter(row -> row.target().name().equals(target))
                    .toList();
        }

        @Override
        public void record(UpgradeJob job) {
            rows.put(job.id(), job);
        }

        UpgradeJob only() {
            assertEquals(1, rows.size(), "one attempt, one job");
            return rows.values().iterator().next();
        }
    }

    private static final class Admins implements PlatformAdminStore {
        @Override
        public boolean exists(UUID userId) {
            return ADMIN_ID.equals(userId);
        }

        @Override
        public List<UUID> list() {
            return List.of(ADMIN_ID);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {}

        @Override
        public void revokeUnlessLast(UUID userId) {}
    }

    private static final class Channel implements ReleaseChannel {
        ReleaseInfo release;

        @Override
        public Optional<ReleaseInfo> latest(String component) {
            return Optional.ofNullable(release);
        }

        @Override
        public Optional<ReleaseInfo> byVersion(String component, String version) {
            return Optional.ofNullable(release).filter(info -> info.version().equals(version));
        }
    }

    private static final class Packages implements ReleasePackageStore {
        final Map<String, byte[]> served = new LinkedHashMap<>();
        final List<String> fetched = new ArrayList<>();
        CountDownLatch hold;
        boolean unpacked;
        boolean writeMigrations;

        @Override
        public void download(String url, Path target) {
            if (hold != null) {
                await(hold);
            }
            byte[] bytes = served.get(url);
            if (bytes == null) {
                throw new IllegalStateException("the release source has no " + url);
            }
            fetched.add(url);
            try {
                Files.createDirectories(target.getParent());
                Files.write(target, bytes);
            } catch (IOException refused) {
                throw new UncheckedIOException(refused);
            }
        }

        @Override
        public boolean downloadIfPresent(String url, Path target) {
            if (!served.containsKey(url)) {
                return false;
            }
            download(url, target);
            return true;
        }

        @Override
        public void unpack(Path archive, Path target) {
            unpacked = true;
            try {
                Files.createDirectories(target);
                Files.writeString(target.resolve("VERSION"), "version " + target.getFileName());
                if (writeMigrations) {
                    // A deliberately stale inventory: V1 is far below anything the running build carries.
                    Path migration = target.resolve("db/migration/sqlite");
                    Files.createDirectories(migration);
                    Files.writeString(migration.resolve("V1__baseline.sql"), "select 1;\n");
                }
            } catch (IOException refused) {
                throw new UncheckedIOException(refused);
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("the test never released the download");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while holding the download", interrupted);
            }
        }
    }

    /**
     * Stands in for the process that comes back: in the delivery the restart hook asks the service manager and
     * {@link UpgradeOutcomeReporter} declares the outcome from {@code run/upgrade-result.json}.
     */
    private static final class Restart implements RestartHook {
        final List<String> reasons = new ArrayList<>();
        Jobs jobs;
        UpgradeJobService service;
        boolean requested = true;
        boolean declaresOutcome = true;

        @Override
        public boolean restart(String reason) {
            reasons.add(reason);
            if (!requested) {
                return false;
            }
            if (declaresOutcome) {
                service.advance(jobs.only().id(), UpgradeStage.SUCCEEDED, 100, "the new process came up");
            }
            return true;
        }
    }

    /**
     * Stands in for the deployment's backup step. The delivery runs a configured command and keeps what it
     * printed; these cases need the three answers that command can give - an artifact, nothing at all, and a
     * failure that must stop the upgrade before the pointer moves.
     */
    private static final class Backups implements BackupHook {
        final List<String> reasons = new ArrayList<>();
        Optional<String> answer = Optional.of("/var/backups/lightningpom.sql");
        RuntimeException fails;

        @Override
        public Optional<String> backup(String reason) {
            reasons.add(reason);
            if (fails != null) {
                throw fails;
            }
            return answer;
        }
    }

    /** These cases do not assert the audit chain; this recorder keeps nothing and satisfies the port. */
    private static final class RecordingAudit implements AuditRecorder {
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
