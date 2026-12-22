package com.lightningpom.core.port;

/**
 * The machine cannot be sent a root-scoped command because it never declared an execution policy.
 *
 * <p>This is not an unreachable agent and not a refusal from the machine: the agent is connected and answered
 * the handshake, but it belongs to the generation before local execution roots existed. There is no older
 * frame to fall back to - the absolute-path command was deleted with protocol 2.0, because a sender naming
 * an arbitrary directory is exactly the thing that could not be verified - so the honest answer is to refuse
 * at the open rather than send something the machine will ignore and report as a hung one.
 */
public class AgentPolicyUnsupportedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AgentPolicyUnsupportedException(String agentName) {
        super("agent " + agentName + " does not advertise the exec.policy capability; upgrade it to a release"
                + " that declares local execution roots under an enforcing policy");
    }

    private AgentPolicyUnsupportedException(String message, boolean carried) {
        super(message);
    }

    /** The same refusal with the owner service's own sentence, for a call that crossed a service boundary. */
    public static AgentPolicyUnsupportedException carryingMessage(String message) {
        return new AgentPolicyUnsupportedException(message, true);
    }
}
