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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The agent's upgrade decisions: the local anchor refuses cheaply, a verified package reports STAGED. */
class AgentUpgradeWorkerTest {

    private record Captured(MsgType type, Object body) {}

    private static final String UPGRADE = "11111111-2222-3333-4444-555555555555";
    private static final String TRANSFER = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final String PACKAGE = "lightningpom-agent-9.9.9.tar.gz";

    @TempDir
    Path dataDir;

    @TempDir
    Path appHome;

    private final List<Captured> sent = new ArrayList<>();
    private KeyPair keyPair;

    /**
     * A Windows runner may lack the privilege to create a symlink; the pointer then cannot be built, so the
     * case steps aside visibly instead of failing on a setup limitation.
     */
    private static void symlink(Path link, Path target) throws java.io.IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | java.io.IOException noLinks) {
            Assumptions.assumeTrue(false, "this filesystem cannot create symbolic links: " + noLinks);
        }
    }

    private AgentUpgradeWorker worker(String anchorBase64) {
        return worker(anchorBase64, false);
    }

    private AgentUpgradeWorker worker(String anchorBase64, boolean allowDowngrade) {
        return new AgentUpgradeWorker(
                UpgradeTrust.parse(anchorBase64),
                "none",
                "",
                "1.0.0",
                allowDowngrade,
                dataDir,
                appHome,
                (type, body) -> sent.add(new Captured(type, body)),
                () -> {});
    }

    private String anchor() throws Exception {
        keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        return Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    private AgentUpgradeOffer offer(byte[] pkg, boolean goodSignature) throws Exception {
        return offer(pkg, "9.9.9", goodSignature);
    }

    private AgentUpgradeOffer offer(byte[] pkg, String version, boolean goodSignature) throws Exception {
        OpaqueBytes sha = OpaqueBytes.of(MessageDigest.getInstance("SHA-256").digest(pkg));
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(goodSignature ? pkg : new byte[] {0, 1, 2});
        OpaqueBytes sig = OpaqueBytes.of(signer.sign());
        OpaqueBytes keyCopy = OpaqueBytes.of(keyPair.getPublic().getEncoded());
        return new AgentUpgradeOffer(UPGRADE, TRANSFER, PACKAGE, version, pkg.length, sha, sig, keyCopy);
    }

    private void pushPackage(byte[] pkg, AgentUpgradeOffer offer, AgentUpgradeWorker w) {
        FileOpen open = new FileOpen(
                TRANSFER,
                FileDirection.PUSH,
                AgentUpgradeWorker.UPGRADE_ROOT_ID,
                PACKAGE,
                pkg.length,
                offer.sha256(),
                131_072,
                true,
                Instant.now().plusSeconds(120));
        w.handleTransfer(MsgType.FILE_OPEN, open);
        w.handleTransfer(MsgType.FILE_CHUNK, new FileChunk(TRANSFER, 0, FileChunk.digestOf(pkg), Base64Bytes.of(pkg)));
        w.handleTransfer(MsgType.FILE_CLOSE, new FileClose(TRANSFER, pkg.length, offer.sha256()));
    }

    private Object last(MsgType type) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            if (sent.get(i).type() == type) {
                return sent.get(i).body();
            }
        }
        return null;
    }

    @Test
    void noAnchorRefusesTheOffer() throws Exception {
        AgentUpgradeWorker w = worker(null);
        assertFalse(w.canUpgrade());
        byte[] pkg = "package".getBytes();
        // build an offer with a throwaway key copy; the refusal is about the missing anchor, not the copy
        keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        w.handleOffer(offer(pkg, true));
        AgentUpgradeOfferAck ack = (AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK);
        assertFalse(ack.accepted());
    }

    @Test
    void aKeyCopyThatDoesNotMatchTheAnchorIsRefused() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        assertTrue(w.canUpgrade());
        byte[] pkg = "package".getBytes();
        AgentUpgradeOffer good = offer(pkg, true);
        // a different key's copy
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        AgentUpgradeOffer bad = new AgentUpgradeOffer(
                UPGRADE,
                TRANSFER,
                PACKAGE,
                "9.9.9",
                pkg.length,
                good.sha256(),
                good.signature(),
                OpaqueBytes.of(other.getPublic().getEncoded()));
        w.handleOffer(bad);
        assertFalse(((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted());
    }

    @Test
    void anOfferOlderThanTheRunningVersionIsRefused() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        byte[] pkg = "package".getBytes();
        w.handleOffer(offer(pkg, "0.9.0", true));
        AgentUpgradeOfferAck ack = (AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK);
        assertFalse(ack.accepted(), "a package that moves backwards is refused before a byte moves");
        assertTrue(ack.reason().contains("older"), "and the reason says which way it moved: " + ack.reason());
    }

    @Test
    void anOlderOfferIsAcceptedOnlyWhenTheMachineAllowsDowngrades() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor, true);
        byte[] pkg = "package".getBytes();
        w.handleOffer(offer(pkg, "0.9.0", true));
        AgentUpgradeOfferAck ack = (AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK);
        assertTrue(ack.accepted(), "the local flag is the only thing that lets a downgrade through: " + ack.reason());
    }

    @Test
    void aVerifiedPackageReportsStaged() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        byte[] pkg = "a signed agent package".getBytes();
        AgentUpgradeOffer offer = offer(pkg, true);
        w.handleOffer(offer);
        assertTrue(((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted());
        assertTrue(w.ownsTransfer(TRANSFER));

        pushPackage(pkg, offer, w);

        AgentUpgradeReport report = (AgentUpgradeReport) last(MsgType.AGENT_UPGRADE_REPORT);
        assertEquals(AgentUpgradePhase.STAGED, report.phase());
        assertTrue(Files.isRegularFile(dataDir.resolve("upgrade").resolve(PACKAGE)));
    }

    @Test
    void aBadSignatureReportsLocalFailedAndRemovesThePackage() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        byte[] pkg = "a signed agent package".getBytes();
        AgentUpgradeOffer offer = offer(pkg, false);
        w.handleOffer(offer);
        assertTrue(((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted());

        pushPackage(pkg, offer, w);

        AgentUpgradeReport report = (AgentUpgradeReport) last(MsgType.AGENT_UPGRADE_REPORT);
        assertEquals(AgentUpgradePhase.LOCAL_FAILED, report.phase());
        assertFalse(Files.exists(dataDir.resolve("upgrade").resolve(PACKAGE)));
    }

    @Test
    void applyWithoutAStagedUpgradeIsRefused() throws Exception {
        AgentUpgradeWorker w = worker(anchor());
        w.handleApply(new AgentUpgradeApply(UPGRADE));
        AgentUpgradeApplyAck ack = (AgentUpgradeApplyAck) last(MsgType.AGENT_UPGRADE_APPLY_ACK);
        assertFalse(ack.accepted());
    }

    @Test
    void cleanupKeepsCurrentAndTheNewestPreviousRelease() throws Exception {
        Path releases = appHome.resolve("releases");
        Files.createDirectories(releases.resolve("1.0.0"));
        Files.createDirectories(releases.resolve("1.0.1"));
        Files.createDirectories(releases.resolve("1.0.2"));
        symlink(appHome.resolve("current"), releases.resolve("1.0.2"));
        Files.setLastModifiedTime(releases.resolve("1.0.0"), FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(releases.resolve("1.0.1"), FileTime.fromMillis(2_000));
        Files.setLastModifiedTime(releases.resolve("1.0.2"), FileTime.fromMillis(3_000));

        worker(anchor()).cleanupReleases();

        assertFalse(Files.exists(releases.resolve("1.0.0")));
        assertTrue(Files.isDirectory(releases.resolve("1.0.1")));
        assertTrue(Files.isDirectory(releases.resolve("1.0.2")));
    }

    /**
     * The release the pointer names is the one running, and the one a rollback would go back to.
     * The cleanup used to count it like any other release and could delete it - a failed upgrade then
     * rolled back to a directory that was gone, and the machine stayed on the bad version with no way back.
     */
    @Test
    void cleanupNeverDeletesTheReleaseThePointerNames() throws Exception {
        Path releases = appHome.resolve("releases");
        Files.createDirectories(releases.resolve("1.0.0"));
        Files.createDirectories(releases.resolve("1.0.1"));
        Files.createDirectories(releases.resolve("1.0.2"));
        // The pointer names the OLDEST release - the shape a rollback leaves behind.
        symlink(appHome.resolve("current"), releases.resolve("1.0.0"));
        Files.setLastModifiedTime(releases.resolve("1.0.0"), FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(releases.resolve("1.0.1"), FileTime.fromMillis(2_000));
        Files.setLastModifiedTime(releases.resolve("1.0.2"), FileTime.fromMillis(3_000));

        worker(anchor()).cleanupReleases();

        assertTrue(
                Files.isDirectory(releases.resolve("1.0.0")),
                "the release the pointer names is the rollback target - deleting it strands the machine");
        assertTrue(Files.isDirectory(releases.resolve("1.0.1")), "the newest previous release is kept");
        assertTrue(Files.isDirectory(releases.resolve("1.0.2")), "the newest release is kept");
    }

    /**
     * The pointer on Windows is a junction, which is not a symbolic link. The cleanup used to ask
     * the filesystem whether the path was a symlink and got "no" on every Windows machine - so the
     * releases directory only ever grew there.
     */
    @Test
    void cleanupRunsWhenThePointerIsNotASymbolicLink() throws Exception {
        Path releases = appHome.resolve("releases");
        Files.createDirectories(releases.resolve("1.0.0"));
        Files.createDirectories(releases.resolve("1.0.1"));
        Files.createDirectories(releases.resolve("1.0.2"));
        // A plain file where the pointer is: not a symlink, so the old guard refused to prune anything.
        Files.writeString(appHome.resolve("current"), "1.0.2");
        Files.setLastModifiedTime(releases.resolve("1.0.0"), FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(releases.resolve("1.0.1"), FileTime.fromMillis(2_000));
        Files.setLastModifiedTime(releases.resolve("1.0.2"), FileTime.fromMillis(3_000));

        worker(anchor()).cleanupReleases();

        assertFalse(
                Files.exists(releases.resolve("1.0.0")),
                "the oldest release is pruned - the cleanup runs even when the pointer is not a symlink");
        assertTrue(Files.isDirectory(releases.resolve("1.0.1")));
        assertTrue(Files.isDirectory(releases.resolve("1.0.2")));
    }

    @Test
    void theSameVersionIsRefused() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        byte[] pkg = "package".getBytes();
        AgentUpgradeOffer good = offer(pkg, true);
        AgentUpgradeOffer same = new AgentUpgradeOffer(
                UPGRADE, TRANSFER, PACKAGE, "1.0.0", pkg.length, good.sha256(), good.signature(), good.publicKeyCopy());
        w.handleOffer(same);
        assertFalse(((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted());
    }

    /**
     * One conversation at a time. The worker used to hold one offer in a single field and overwrite it,
     * so a second offer arriving while the first package was still being pushed blinded the first transfer's
     * FILE_FINISHED - its STAGED report never left, and its transfer id stayed in the routing set forever.
     */
    @Test
    void aSecondOfferWhileOneIsInFlightIsRefusedAndTheFirstStillStages() throws Exception {
        String anchor = anchor();
        AgentUpgradeWorker w = worker(anchor);
        byte[] pkg = "a signed agent package".getBytes();
        AgentUpgradeOffer first = offer(pkg, true);
        w.handleOffer(first);
        assertTrue(((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted());

        String otherUpgrade = "99999999-8888-7777-6666-555555555555";
        String otherTransfer = "12345678-1234-1234-1234-123456789012";
        AgentUpgradeOffer second = new AgentUpgradeOffer(
                otherUpgrade,
                otherTransfer,
                PACKAGE,
                "9.9.9",
                pkg.length,
                first.sha256(),
                first.signature(),
                first.publicKeyCopy());
        w.handleOffer(second);
        assertFalse(
                ((AgentUpgradeOfferAck) last(MsgType.AGENT_UPGRADE_OFFER_ACK)).accepted(),
                "a second offer must not replace the one that is still in flight");

        pushPackage(pkg, first, w);

        AgentUpgradeReport report = (AgentUpgradeReport) last(MsgType.AGENT_UPGRADE_REPORT);
        assertEquals(AgentUpgradePhase.STAGED, report.phase(), "the first transfer still reports");
        assertFalse(w.ownsTransfer(TRANSFER), "its transfer id is released once the package is closed");
    }

    /**
     * The helper's result used to be deleted before the marker was read, so a marker that was gone
     * consumed the verdict on the way to discovering it could not be attributed - nobody was ever told.
     */
    @Test
    void aHelperResultWithoutAMarkerIsNotConsumed() throws Exception {
        Path staging = Files.createDirectories(dataDir.resolve("upgrade"));
        Files.writeString(staging.resolve("result.txt"), "ROLLED_BACK not-alive");

        worker(anchor()).reportPendingOutcome();

        assertTrue(Files.isRegularFile(staging.resolve("result.txt")), "the result stays for an operator to read");
        assertNull(last(MsgType.AGENT_UPGRADE_REPORT), "nothing can be reported without an attempt id");
    }

    @Test
    void aHelperResultIsReportedAndBothFilesAreConsumed() throws Exception {
        Path staging = Files.createDirectories(dataDir.resolve("upgrade"));
        Files.writeString(staging.resolve("result.txt"), "ROLLED_BACK not-alive");
        Files.writeString(staging.resolve("last-upgrade.txt"), "upgrade-under-test");

        worker(anchor()).reportPendingOutcome();

        AgentUpgradeReport report = (AgentUpgradeReport) last(MsgType.AGENT_UPGRADE_REPORT);
        assertEquals("upgrade-under-test", report.upgradeId());
        assertEquals(AgentUpgradePhase.ROLLED_BACK, report.phase());
        assertFalse(Files.exists(staging.resolve("result.txt")), "the result is consumed with its marker");
        assertFalse(Files.exists(staging.resolve("last-upgrade.txt")), "the marker goes with the result");
    }
}
