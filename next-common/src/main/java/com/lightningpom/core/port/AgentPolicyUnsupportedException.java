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
        this(agentName, false);
    }

    private AgentPolicyUnsupportedException(String message, boolean carried) {
        super(
                carried
                        ? message
                        : "agent " + message + " does not advertise the exec.policy capability; upgrade it to a release"
                                + " that declares local execution roots under an enforcing policy");
    }

    /** The same refusal with the owner service's own sentence, for a call that crossed a service boundary. */
    public static AgentPolicyUnsupportedException carryingMessage(String message) {
        return new AgentPolicyUnsupportedException(message, true);
    }
}
