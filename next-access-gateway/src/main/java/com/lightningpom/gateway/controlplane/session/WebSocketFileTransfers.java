package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;

/**
 * Sends the cancel, and wakes the driver this instance is blocking.
 *
 * <p>Both halves are needed and they are not the same thing. Telling the peer stops the bytes on the wire and
 * deletes the partial it holds; waking the local driver is what frees the request thread that is parked on a
 * reply queue. Doing only the first leaves an operator waiting for a peer that has already stopped, and doing
 * only the second leaves a customer machine finishing a transfer nobody wants any more.
 */
public class WebSocketFileTransfers implements FileTransferControl {

    private final AgentSessionHandler sessions;

    public WebSocketFileTransfers(AgentSessionHandler sessions) {
        this.sessions = sessions;
    }

    @Override
    public boolean cancel(AgentRecord agent, String transferId, String reason) {
        // No session here is not "no such transfer": in a cluster the agent is connected to a sibling, and the
        // instruction the caller already recorded is what that sibling's driver reads. Saying false lets the
        // caller report the decision it actually made instead of an outage it did not observe.
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElse(null);
        if (session == null || !session.cancelTransfer(transferId, reason)) {
            return false;
        }

        try {
            session.send(MsgType.FILE_CANCEL, new FileCancel(transferId, reason));
        } catch (UncheckedIOException | IllegalStateException gone) {
            throw new AgentUnreachableException(
                    "agent " + agent.name() + " closed before the cancel for " + transferId + " could be sent", gone);
        }
        return true;
    }
}
