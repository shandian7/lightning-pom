package com.lightningpom.core.port;

/**
 * The machine cannot be sent a root-scoped command because it never declared an execution policy.
 *
 * <p>This is not an unreachable agent and not a refusal from the machine: the agent is connected and answered
 * the handshake, but it belongs to the generation before local execution roots existed. Sending the V2 frame
 * to it would be worse than refusing - the frame would be ignored and the command would be reported as a
 * timeout, which is indistinguishable from a hung machine. Refusing at the open is the honest answer.
 *
 * <p>A deployment may opt into sending the legacy frame to such a machine instead. That decision belongs to
 * the caller and is always labelled unattested: the command ran without the local boundary the V2 frame asks
 * for, and the result must not be read as if it had.
 */
public class AgentPolicyUnsupportedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AgentPolicyUnsupportedException(String agentName) {
        super("agent " + agentName + " does not advertise the exec.policy capability; upgrade the agent or"
                + " explicitly allow legacy dispatch and mark the result unattested");
    }
}
