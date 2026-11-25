package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionRejectedException;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.ProtocolVersion;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentEnrollmentReconcileTest {

    @Test
    void aSignedAcknowledgementRestoresTheLocalMarker(@TempDir Path dir) throws Exception {
        AgentKeyStore keys = new AgentKeyStore(dir);
        AgentKeyStore.AgentIdentity identity = keys.loadOrGenerate();

        assertEquals(
                AgentEnrollment.Outcome.READY,
                AgentEnrollment.reconcile(
                        timeout -> new HelloAck(ProtocolVersion.CURRENT, "session-1", "agent-1", 15_000),
                        dir,
                        identity,
                        "web-1"));
        assertTrue(keys.isEnrolled(identity));
    }

    @Test
    void anExplicitRefusalIsFinalButATransportFailureIsRetryable(@TempDir Path dir) throws Exception {
        AgentKeyStore keys = new AgentKeyStore(dir);
        AgentKeyStore.AgentIdentity identity = keys.loadOrGenerate();

        assertEquals(
                AgentEnrollment.Outcome.FATAL,
                AgentEnrollment.reconcile(
                        timeout -> {
                            throw new AgentSessionRejectedException("revoked");
                        },
                        dir,
                        identity,
                        "web-1"));
        assertEquals(
                AgentEnrollment.Outcome.RETRY,
                AgentEnrollment.reconcile(
                        timeout -> {
                            throw new IllegalStateException("offline");
                        },
                        dir,
                        identity,
                        "web-1"));
    }
}
