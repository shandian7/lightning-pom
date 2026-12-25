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
package com.lightningpom.agent.upgrade;

import com.lightningpom.agent.file.FilePushReceiver;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.file.TransferSink;
import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The agent's side of self-upgrade. It owns a private {@link FilePushReceiver} over a reserved
 * {@code upgrade} root pointing at the staging directory — separate from the tenant file face, so an upgrade
 * package never lands in a root an operator exposed, never enters the transfer ledger, and never appears in the
 * heartbeat's completed-transfer list (that list reads the tenant receiver only).
 *
 * <p>The conversation is two-phase. An offer is checked against the LOCAL anchor and refused cheaply before a
 * byte moves; the package then rides the ordinary FILE_OPEN/CHUNK/CLOSE frames, whose whole-file SHA-256 the
 * receiver already verifies. Only after a successful close does this worker add the Ed25519 signature check and
 * report STAGED. APPLY is the point of no return: write the helper, launch it detached, answer, exit 0.
 */
public final class AgentUpgradeWorker {

    /** A package is tens of mebibytes; the cap is generous headroom, not the old version's ten-mebibyte cliff. */
    public static final long MAX_PACKAGE_BYTES = 268_435_456L;

    public static final String UPGRADE_ROOT_ID = "upgrade";

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.upgrade");

    private final UpgradeTrust trust;
    private final String serviceManager;
    private final String serviceManagerPrefix;
    private final String currentVersion;
    private final boolean allowDowngrade;
    private final Path stagingDir;
    private final Path appHome;
    private final TransferSink sink;
    private final Runnable exitHook;
    private final FilePushReceiver receiver;
    private final Set<String> ownedTransfers = ConcurrentHashMap.newKeySet();
    private final Map<String, AgentUpgradeOffer> offers = new ConcurrentHashMap<>();
    private final ReentrantLock offerLock = new ReentrantLock();

    public AgentUpgradeWorker(
            UpgradeTrust trust,
            String serviceManager,
            String serviceManagerPrefix,
            String currentVersion,
            boolean allowDowngrade,
            Path dataDirectory,
            Path appHome,
            TransferSink sink,
            Runnable exitHook) {
        this.trust = trust;
        this.serviceManager = serviceManager;
        this.serviceManagerPrefix = serviceManagerPrefix;
        this.currentVersion = currentVersion;
        this.allowDowngrade = allowDowngrade;
        this.stagingDir = dataDirectory.resolve("upgrade");
        this.appHome = appHome;
        this.sink = sink;
        this.exitHook = exitHook;
        FilePushReceiver built;
        try {
            Files.createDirectories(stagingDir);
            FileRoots roots = FileRoots.parse(UPGRADE_ROOT_ID + "=" + stagingDir.toAbsolutePath(), MAX_PACKAGE_BYTES);
            built = new FilePushReceiver(roots, PartialTransfer.workspaceUnder(stagingDir));
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "upgrade staging is not usable; self-upgrade is off", e);
            built = FilePushReceiver.disabled();
        }
        this.receiver = built;
    }

    /** The capability is a promise about code that exists: an anchor configured and a staging dir it can write. */
    public boolean canUpgrade() {
        return trust != null && receiver.canAcceptFiles() && appHome != null;
    }

    public boolean isUpgradeRoot(String rootId) {
        return UPGRADE_ROOT_ID.equals(rootId);
    }

    public boolean ownsTransfer(String transferId) {
        return ownedTransfers.contains(transferId);
    }

    public void handleOffer(AgentUpgradeOffer offer) {
        String refusal = refusalFor(offer);
        if (refusal == null) {
            offerLock.lock();
            try {
                // One conversation at a time. A second offer while another is still transferring, or
                // staged and waiting to be applied, would put two packages in the same staging
                // directory and let a second APPLY build a helper over the first one's swap.
                if (!offers.isEmpty()) {
                    refusal = "another upgrade is already in flight on this machine";
                } else {
                    offers.put(offer.upgradeId(), offer);
                    ownedTransfers.add(offer.transferId());
                }
            } finally {
                offerLock.unlock();
            }
        }
        if (refusal != null) {
            sink.send(MsgType.AGENT_UPGRADE_OFFER_ACK, AgentUpgradeOfferAck.refuse(offer.upgradeId(), refusal));
            return;
        }
        sink.send(MsgType.AGENT_UPGRADE_OFFER_ACK, AgentUpgradeOfferAck.accept(offer.upgradeId()));
        sink.send(
                MsgType.AGENT_UPGRADE_PROGRESS,
                new AgentUpgradeProgress(offer.upgradeId(), "DOWNLOADING", 5, "the package is on its way"));
    }

    private String refusalFor(AgentUpgradeOffer offer) {
        if (trust == null) {
            return "no local upgrade anchor is configured";
        }
        if (!trust.matchesCopy(offer.publicKeyCopy())) {
            return "the offered key copy does not match this machine's anchor";
        }
        if (!UpgradeHelper.platformSupported()) {
            return "no upgrade helper for this platform";
        }
        if (!receiver.canAcceptFiles()) {
            return "the upgrade staging directory is not writable";
        }
        if (offer.toVersion().equals(currentVersion)) {
            return "the package is the version already running";
        }
        if (!allowDowngrade) {
            // The platform refuses a package that is not newer, but the platform is not the boundary: a
            // compromised control plane could offer an older release that carries a known hole. The agent
            // answers for its own installation, so the check is repeated here and only an explicit local
            // flag lets a downgrade through.
            int order;
            try {
                order = AgentVersions.compare(offer.toVersion(), currentVersion);
            } catch (IllegalArgumentException unreadable) {
                return "cannot compare the offered version with the one this agent reports: " + unreadable.getMessage();
            }
            if (order < 0) {
                return "the offered package is older than the version running;"
                        + " downgrades need --allow-downgrade on this machine";
            }
        }
        try {
            long usable = Files.getFileStore(stagingDir).getUsableSpace();
            if (usable < offer.sizeBytes() * 3L) {
                return "disk below three copies of the package";
            }
        } catch (IOException e) {
            return "cannot read the staging disk: " + e.getMessage();
        }
        return null;
    }

    /** Routes one push frame to the private receiver, watching for the close that ends this upgrade's transfer. */
    public void handleTransfer(MsgType type, Object body) {
        TransferSink watching = (t, b) -> {
            sink.send(t, b);
            if (t == MsgType.FILE_FINISHED && b instanceof FileFinished finished) {
                // The frame names the transfer, not the upgrade: the offer is found by the transfer it
                // owns, so a second offer can never blind the first one's report.
                AgentUpgradeOffer offer = offerFor(finished.transferId());
                if (offer != null) {
                    onTransferFinished(offer, finished);
                }
            }
        };
        receiver.handle(type, body, watching);
    }

    private AgentUpgradeOffer offerFor(String transferId) {
        return offers.values().stream()
                .filter(offer -> offer.transferId().equals(transferId))
                .findFirst()
                .orElse(null);
    }

    private void onTransferFinished(AgentUpgradeOffer offer, FileFinished finished) {
        ownedTransfers.remove(offer.transferId());
        if (!finished.succeeded()) {
            offers.remove(offer.upgradeId());
            sink.send(
                    MsgType.AGENT_UPGRADE_REPORT,
                    new AgentUpgradeReport(offer.upgradeId(), AgentUpgradePhase.LOCAL_FAILED, finished.detail()));
            return;
        }
        Path staged = stagingDir.resolve(offer.packageName());
        try {
            // Both checks stream the file: a package may be a quarter of a gibibyte, and holding it
            // whole in memory on a small machine is how the upgrade became the outage.
            if (!UpgradeFileSupport.sha256(staged).equals(offer.sha256().toHex())) {
                failStaged(offer, staged, "the staged package digest does not match the offer");
                return;
            }
            if (!trust.verify(staged, offer.signature())) {
                failStaged(offer, staged, "the package signature does not verify against the local anchor");
                return;
            }
            sink.send(
                    MsgType.AGENT_UPGRADE_PROGRESS,
                    new AgentUpgradeProgress(
                            offer.upgradeId(), "STAGED", 70, "staged and verified against the local anchor"));
            sink.send(MsgType.AGENT_UPGRADE_REPORT, AgentUpgradeReport.staged(offer.upgradeId()));
        } catch (IOException e) {
            failStaged(offer, staged, "cannot read the staged package: " + e.getMessage());
        }
    }

    private void failStaged(AgentUpgradeOffer offer, Path staged, String reason) {
        offers.remove(offer.upgradeId());
        try {
            Files.deleteIfExists(staged);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "could not remove a refused package", e);
        }
        sink.send(
                MsgType.AGENT_UPGRADE_REPORT,
                new AgentUpgradeReport(offer.upgradeId(), AgentUpgradePhase.LOCAL_FAILED, reason));
    }

    public void handleApply(AgentUpgradeApply apply) {
        AgentUpgradeOffer offer = offers.get(apply.upgradeId());
        if (offer == null) {
            sink.send(
                    MsgType.AGENT_UPGRADE_APPLY_ACK,
                    AgentUpgradeApplyAck.refuse(apply.upgradeId(), "no staged upgrade"));
            return;
        }
        Path staged = stagingDir.resolve(offer.packageName());
        if (!Files.isRegularFile(staged)) {
            offers.remove(offer.upgradeId());
            sink.send(
                    MsgType.AGENT_UPGRADE_APPLY_ACK,
                    AgentUpgradeApplyAck.refuse(apply.upgradeId(), "the staged package is gone"));
            return;
        }
        try {
            // The next process reads the marker to attribute the helper's result to this upgrade.
            Files.writeString(stagingDir.resolve("last-upgrade.txt"), offer.upgradeId());
            writeHelper(offer);
            cleanupReleases();
            launchDetached(stagingDir.resolve(UpgradeHelper.isWindows() ? "helper.cmd" : "helper.sh"));
        } catch (IOException | RuntimeException e) {
            offers.remove(apply.upgradeId());
            sink.send(
                    MsgType.AGENT_UPGRADE_APPLY_ACK,
                    AgentUpgradeApplyAck.refuse(apply.upgradeId(), "cannot start the helper: " + e.getMessage()));
            return;
        }
        sink.send(
                MsgType.AGENT_UPGRADE_PROGRESS,
                new AgentUpgradeProgress(offer.upgradeId(), "APPLYING", 90, "the helper is starting"));
        sink.send(MsgType.AGENT_UPGRADE_APPLY_ACK, AgentUpgradeApplyAck.exiting(apply.upgradeId()));
        exitHook.run();
    }

    private Path writeHelper(AgentUpgradeOffer offer) throws IOException {
        String resultFile = stagingDir.resolve("result.txt").toAbsolutePath().toString();
        boolean windows = UpgradeHelper.isWindows();
        String content = windows
                ? UpgradeHelper.windows(
                        appHome.toString(),
                        stagingDir.resolve(offer.packageName()).toString(),
                        offer.toVersion(),
                        currentVersion,
                        serviceManager,
                        resultFile)
                : UpgradeHelper.posix(
                        appHome.toString(),
                        stagingDir.resolve(offer.packageName()).toString(),
                        offer.toVersion(),
                        currentVersion,
                        serviceManager,
                        serviceManagerPrefix,
                        resultFile);
        Path helper = stagingDir.resolve(windows ? "helper.cmd" : "helper.sh");
        Files.writeString(helper, content);
        if (!windows) {
            helper.toFile().setExecutable(true, false);
        }
        return helper;
    }

    private void launchDetached(Path helper) throws IOException {
        ProcessBuilder builder = UpgradeHelper.isWindows()
                ? new ProcessBuilder("cmd", "/c", "start", "", "/b", helper.toString())
                : new ProcessBuilder(
                        "sh", "-c", "nohup '" + helper.toString().replace("'", "'\\''") + "' >/dev/null 2>&1 &");
        builder.directory(appHome.toFile());
        builder.inheritIO();
        builder.start();
    }

    /**
     * After a restart, report whatever the helper recorded so the control plane reads the helper's own outcome
     * rather than inferring it from a version that did not move. The result file is consumed once.
     *
     * <p>The marker is read <em>before</em> the result is touched. The order used to be the other way round,
     * and a missing marker then consumed the helper's verdict on the way to discovering that it could not be
     * attributed to anything - the result was gone and nobody was ever told.
     */
    public void reportPendingOutcome() {
        Path result = stagingDir.resolve("result.txt");
        if (!Files.isRegularFile(result)) {
            return;
        }
        String upgradeId = lastUpgradeId();
        if (upgradeId == null) {
            // Nothing names the attempt, so nothing can be reported; the result stays for an operator to
            // read rather than being deleted in silence.
            LOG.log(System.Logger.Level.WARNING, "a helper result has no upgrade marker; leaving it in place");
            return;
        }
        try {
            String line = Files.readString(result).trim();
            if (line.startsWith("STARTED_NEW")) {
                // The control plane learns the success from the HELLO version, not from this file.
                clearOutcome();
                return;
            }
            AgentUpgradePhase phase =
                    line.startsWith("ROLLED_BACK") ? AgentUpgradePhase.ROLLED_BACK : AgentUpgradePhase.LOCAL_FAILED;
            sink.send(MsgType.AGENT_UPGRADE_REPORT, new AgentUpgradeReport(upgradeId, phase, line));
            clearOutcome();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot read the helper result file", e);
        }
    }

    /** Consumes the helper's outcome: the marker and the result go together, never one without the other. */
    private void clearOutcome() {
        try {
            Files.deleteIfExists(stagingDir.resolve("result.txt"));
            Files.deleteIfExists(stagingDir.resolve("last-upgrade.txt"));
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "cannot clear the helper outcome files", e);
        }
    }

    private String lastUpgradeId() {
        Path marker = stagingDir.resolve("last-upgrade.txt");
        try {
            return Files.isRegularFile(marker) ? Files.readString(marker).trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    public void cleanupReleases() {
        UpgradeFileSupport.cleanupReleases(appHome, LOG);
    }

    public void sessionEnded() {
        // The control plane fails an attempt whose session ended rather than resuming it, so nothing this
        // worker holds for the old socket can complete; keeping it would refuse the next session's offer.
        offers.clear();
        ownedTransfers.clear();
        receiver.sessionEnded();
    }
}
