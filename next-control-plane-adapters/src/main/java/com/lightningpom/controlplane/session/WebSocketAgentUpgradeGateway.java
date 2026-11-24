package com.lightningpom.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.protocol.AgentUpgradeApply;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Drives the two-phase upgrade over the agent's live session (M15-10). The package rides FILE_OPEN/CHUNK/CLOSE
 * under the reserved {@code upgrade} root; the agent's private receiver keeps it out of the tenant ledger.
 */
public class WebSocketAgentUpgradeGateway implements AgentUpgradeGateway {

    private final AgentSessionHandler sessions;
    private final Duration offerTimeout;
    private final Duration pushTimeout;
    private final Duration applyTimeout;

    public WebSocketAgentUpgradeGateway(AgentSessionHandler sessions) {
        this(sessions, Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofSeconds(30));
    }

    /**
     * The gateway with its three deadlines spelled out. The push deadline is the observation window, so a
     * package that cannot be pushed in that time is not pushed at all - and the key that sets it is the
     * one the runbook names.
     */
    public WebSocketAgentUpgradeGateway(
            AgentSessionHandler sessions, Duration offerTimeout, Duration pushTimeout, Duration applyTimeout) {
        this.sessions = sessions;
        this.offerTimeout = offerTimeout;
        this.pushTimeout = pushTimeout;
        this.applyTimeout = applyTimeout;
    }

    @Override
    public AgentUpgradeOfferAck offer(AgentRecord agent, AgentUpgradeOffer offer) {
        AgentSession session = session(agent);
        CompletableFuture<AgentUpgradeOfferAck> ack = session.stageUpgradeOffer(offer.upgradeId());
        send(session, MsgType.AGENT_UPGRADE_OFFER, offer);
        return await(ack, offerTimeout, session, offer.upgradeId(), "offer");
    }

    @Override
    public AgentUpgradeReport push(AgentRecord agent, AgentUpgradeOffer offer, byte[] packageBytes) {
        AgentSession session = session(agent);
        CompletableFuture<AgentUpgradeReport> report = session.stageUpgradeReport(offer.upgradeId());
        String transferId = offer.transferId();
        OpaqueBytes whole = OpaqueBytes.of(sha256(packageBytes));
        send(
                session,
                MsgType.FILE_OPEN,
                new FileOpen(
                        transferId,
                        FileDirection.PUSH,
                        "upgrade",
                        offer.packageName(),
                        packageBytes.length,
                        whole,
                        FileOpen.MAX_CHUNK_BYTES,
                        true,
                        Instant.now().plus(pushTimeout)));
        int block = 0;
        for (int offset = 0; offset < packageBytes.length; offset += FileOpen.MAX_CHUNK_BYTES) {
            int end = Math.min(packageBytes.length, offset + FileOpen.MAX_CHUNK_BYTES);
            byte[] chunk = Arrays.copyOfRange(packageBytes, offset, end);
            send(
                    session,
                    MsgType.FILE_CHUNK,
                    new FileChunk(transferId, block++, OpaqueBytes.of(sha256(chunk)), Base64Bytes.of(chunk)));
        }
        send(session, MsgType.FILE_CLOSE, new FileClose(transferId, packageBytes.length, whole));
        return await(report, pushTimeout, session, offer.upgradeId(), "package");
    }

    @Override
    public AgentUpgradeApplyAck apply(AgentRecord agent, String upgradeId) {
        AgentSession session = session(agent);
        CompletableFuture<AgentUpgradeApplyAck> ack = session.stageUpgradeApply(upgradeId);
        send(session, MsgType.AGENT_UPGRADE_APPLY, new AgentUpgradeApply(upgradeId));
        return await(ack, applyTimeout, session, upgradeId, "apply");
    }

    private AgentSession session(AgentRecord agent) {
        return sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsUpgrade)
                .orElseThrow(() ->
                        new AgentUnreachableException("agent " + agent.name() + " holds no live upgrade session"));
    }

    private static void send(AgentSession session, MsgType type, Object body) {
        try {
            session.send(type, body);
        } catch (UncheckedIOException | IllegalStateException gone) {
            throw new AgentUnreachableException("agent closed during the upgrade", gone);
        }
    }

    private static <T> T await(
            CompletableFuture<T> future, Duration timeout, AgentSession session, String upgradeId, String phase) {
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            session.abandonUpgrade(upgradeId);
            throw new AgentUnreachableException("agent did not answer the upgrade " + phase, slow);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            session.abandonUpgrade(upgradeId);
            throw new AgentUnreachableException("interrupted while waiting for the upgrade " + phase, interrupted);
        } catch (ExecutionException failed) {
            session.abandonUpgrade(upgradeId);
            if (failed.getCause() instanceof AgentUnreachableException gone) {
                throw gone;
            }
            throw new AgentUnreachableException("agent failed the upgrade " + phase, failed.getCause());
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
