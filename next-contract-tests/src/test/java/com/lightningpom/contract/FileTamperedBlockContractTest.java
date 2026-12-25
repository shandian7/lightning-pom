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
package com.lightningpom.contract;

import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.controlplane.session.RawTransferFrames;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.controlplane.ControlPlaneApplication;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.CancelWatch;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.SessionPaths;
import com.lightningpom.session.transfer.PartialTransfer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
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
 * A block that was changed on the way, sent over a real socket to a real agent process's receiver, on real
 * disk — the one claim the production sender structurally cannot make.
 *
 * <p>Every other test in this suite pushes through {@code WebSocketFilePushGateway}, which computes each
 * block's digest from the very bytes it is about to write. That is the right thing for a sender and it makes
 * the tamper unproducible: no amount of test setup drives the gateway into shipping a block that disagrees
 * with its own declaration. So "the receiver checks per block" lived at unit level only, on a hand-built
 * receiver. The fix is not a weaker assertion but a dishonest sender, and {@link RawTransferFrames} is that
 * sender — everything downstream of it is the product.
 *
 * <p>Two directions of the same lie are tested, because the check has two inputs and a receiver that trusted
 * the wrong one would pass half of this: bytes that do not match a true digest, and a digest that does not
 * match true bytes. Both must be refused, and a refusal must publish nothing and leave no partial behind —
 * the blocks a resume is supposed to keep are kept only for transfers somebody might still finish.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class FileTamperedBlockContractTest {

    private static final String DATABASE = "target/contract-tamper-" + UUID.randomUUID() + ".db";
    private static final int CHUNK_BYTES = 4096;
    private static final byte[] GOOD = payload();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AgentSessionHandler sessions;

    @Test
    void bytesThatDoNotMatchTheirOwnDigestAreRefusedBeforeTheyAreWritten(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("edge-flip");
        String transferId = UUID.randomUUID().toString();

        // one block, not the file: a payload of the wrong length is refused by the length check, and a test
        // that passes for that reason would leave the digest check unproven.
        byte[] honestBlock = firstBlock();
        byte[] flipped = honestBlock.clone();
        flipped[0] = (byte) ~flipped[0];
        Refusal refusal =
                tamper(agent, agentHome, root, transferId, "flipped.bin", 0, FileChunk.digestOf(honestBlock), flipped);

        assertEquals(
                ErrorCode.INVALID_REQUEST,
                refusal.finished().code(),
                "a block whose bytes are not what its digest says is the receiver's own rejection, "
                        + "not a transport failure: " + refusal.finished().detail());
        assertFalse(Files.exists(root.resolve("flipped.bin")), "a refused transfer publishes nothing");
        assertFalse(
                Files.exists(partialOf(agentHome, transferId)),
                "and it keeps no partial: nothing here is resumable, because the bytes it was handed are lies");
        assertFalse(Files.exists(sidecarOf(agentHome, transferId)), "the sidecar goes with it");
    }

    /**
     * The other half of the check, and the half a receiver can get wrong while still catching real traffic:
     * compare the declared digest against the <em>declared</em> value twice instead of against the bytes that
     * arrived, and this transfer fails while every honest one still passes. The bytes here are exactly the
     * good ones, so a refusal can only come from reading {@code sha256} as a claim about the payload.
     */
    @Test
    void aDigestThatDoesNotMatchTheBytesItTravelsWithIsRefusedEvenThoughTheBytesAreFine(@TempDir Path agentHome)
            throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("edge-claim");
        String transferId = UUID.randomUUID().toString();

        OpaqueBytes claimAboutSomeOtherBlock =
                FileChunk.digestOf("block zero was a different file".getBytes(StandardCharsets.UTF_8));
        Refusal refusal = tamper(
                agent, agentHome, root, transferId, "wrong-claim.bin", 0, claimAboutSomeOtherBlock, firstBlock());

        assertFalse(
                refusal.finished().succeeded(),
                "the receiver was told one digest and given bytes matching another; publishing that is the "
                        + "exact failure the per-block digest exists to stop");
        assertEquals(ErrorCode.INVALID_REQUEST, refusal.finished().code());
        assertFalse(Files.exists(root.resolve("wrong-claim.bin")));
    }

    /**
     * After refusing, the agent is still a working agent on the same session, and a real push through the real
     * gateway still lands byte-identical. A rejection that killed the session or left the receiver holding a
     * half-written state machine would still satisfy the two tests above while breaking the machine for the
     * next transfer — which is the part only a live session can show.
     */
    @Test
    void theRefusalIsAboutOneTransferAndNotAboutTheSession(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Path source = Files.write(agentHome.resolve("source.bin"), GOOD);
        Enrolled agent = enroll("edge-after");
        String tamperedId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));

            RawTransferFrames frames =
                    RawTransferFrames.drive(sessions, agent.record().id(), tamperedId);
            try {
                frames.open(open(tamperedId, "poisoned.bin", GOOD.length, fileDigest(GOOD)));
                frames.awaitReply(FileOpenAck.class);
                byte[] broken = firstBlock();
                broken[broken.length - 1] = 0;
                frames.chunk(0, FileChunk.digestOf(firstBlock()), broken);
                assertInstanceOf(FileFinished.class, frames.awaitAnyReply());
            } finally {
                frames.release();
            }

            String cleanId = UUID.randomUUID().toString();
            StandingInLedger clean = new StandingInLedger();
            new WebSocketFilePushGateway(
                            sessions,
                            new CancelWatch(clean),
                            new ProgressWatch(clean),
                            CHUNK_BYTES,
                            Duration.ofMinutes(10))
                    .push(
                            agent.record(),
                            new FilePush(
                                    cleanId, source, "apps", "after-tamper.bin", GOOD.length, fileDigest(GOOD), false));

            assertArrayEquals(
                    GOOD,
                    Files.readAllBytes(root.resolve("after-tamper.bin")),
                    "the next transfer on the same session still produces the file, byte for byte");
            assertTrue(
                    sessions.sessionFor(agent.record().id())
                            .filter(s -> s.isAuthenticated())
                            .isPresent(),
                    "and the session it arrived on is the one that refused the block");
        }

        assertFalse(Files.exists(root.resolve("poisoned.bin")), "the refused one still published nothing");
    }

    /**
     * Opens a transfer, then sends one honest-looking block carrying content the caller chose, and hands back
     * whatever terminal frame the agent answered with. Everything here is the real receiver; only the sender
     * is not.
     */
    private Refusal tamper(
            Enrolled agent,
            Path agentHome,
            Path root,
            String transferId,
            String relativePath,
            int index,
            OpaqueBytes declaredDigest,
            byte[] bytes)
            throws Exception {
        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            RawTransferFrames frames =
                    RawTransferFrames.drive(sessions, agent.record().id(), transferId);
            try {
                frames.open(open(transferId, relativePath, GOOD.length, fileDigest(GOOD)));
                FileOpenAck holes = frames.awaitReply(FileOpenAck.class);
                assertEquals(
                        List.of(0, 1),
                        holes.missingBlocks(),
                        "a brand-new transfer is asked for every block, which is what makes index " + index
                                + " a block the receiver has not seen");
                frames.chunk(index, declaredDigest, bytes);
                TransferFrame reply = frames.awaitAnyReply();
                FileFinished finished = assertInstanceOf(
                        FileFinished.class,
                        reply,
                        "an acknowledgement arrived for a block that does not match its digest — the check did"
                                + " not run on the bytes that arrived: " + reply);
                return new Refusal(finished);
            } finally {
                frames.release();
            }
        }
    }

    private record Refusal(FileFinished finished) {}

    private static FileOpen open(String transferId, String relativePath, long size, OpaqueBytes digest) {
        return new FileOpen(
                transferId,
                FileDirection.PUSH,
                "apps",
                relativePath,
                size,
                digest,
                CHUNK_BYTES,
                false,
                Instant.now().plus(Duration.ofMinutes(10)));
    }

    private static byte[] firstBlock() {
        return Arrays.copyOfRange(GOOD, 0, CHUNK_BYTES);
    }

    /** Two full blocks: enough that a tampered first block leaves a second one unsent, so "no publish" is a
     * statement about the refusal and not about an incomplete file. */
    private static byte[] payload() {
        byte[] bytes = new byte[CHUNK_BYTES * 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private static OpaqueBytes fileDigest(byte[] content) throws Exception {
        return OpaqueBytes.of(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private Enrolled enroll(String name) {
        Instant now = Instant.now();
        String digest = "pp" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, TenantId.STANDALONE, name, "operator", now.plusSeconds(600), null));
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));
        AgentRecord record = agents.findById(TenantId.STANDALONE, agentId)
                .orElseThrow(() -> new AssertionError("the agent row vanished"));
        return new Enrolled(record, publicKey, pair.getPrivate());
    }

    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root) {
        AgentFileRoles files =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, 1L << 26), agentHome.resolve("agent-data"));
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        return new AgentSessionClient(endpoint, agent.record().name(), agent.publicKey(), agent.privateKey(), files);
    }

    private static Path partialOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".partial");
    }

    private static Path sidecarOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".meta");
    }

    private record Enrolled(AgentRecord record, OpaqueBytes publicKey, PrivateKey privateKey) {}
}
