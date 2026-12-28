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
package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerExecOpen;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Opens one interactive process inside one container, for a caller who may manage Docker there.
 *
 * <p>Opening a terminal is an event somebody caused, unlike watching a container's logs: the row names the
 * machine, the container, the user the process runs as and a bounded summary of the argv. Input and output are
 * deliberately absent - what an operator typed into a shell is not evidence this chain is allowed to keep, and
 * the first slice's daemon never sends those frames to the platform as plain text a human did not ask for.
 *
 * <p>The audit row is written after the gateway accepted the request, the same order container actions use: an
 * agent that never advertised Docker, or a machine this tenant does not hold, leaves no event because nothing
 * was started. "One row per session" is therefore true by construction: this method is called once to open the
 * session, and the frames that follow do not append.
 *
 * <p>The request's own shape is checked before the machine is resolved, because an operator who typed a bad
 * container id or an over-long argv should be told that, not "agent unreachable" by a machine that was never
 * asked. The wire record repeats the bounds where it is built with the request id; this is the earlier refusal,
 * not a substitute.
 */
public final class OpenDockerExecUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER;

    /** The verb the chain records; one row per opened session, never one per frame. */
    public static final String VERB = "docker.exec";

    /**
     * How much of the joined argv the detail keeps. The chain has a 2,048-character detail column and the
     * container id and user are in the same line, so the summary is its own bound rather than a truncation of
     * the whole thing - a clipped word at the end is still a command an operator can recognise.
     */
    static final int MAX_ARGV_CHARS = 512;

    /**
     * The request id used to run the wire record's own checks before one is minted. The record validates the id
     * too, so this is any well-formed placeholder; it never reaches the session.
     */
    private static final String VALIDATION_REQUEST_ID = "validate-exec-open";

    private final AgentStore agents;
    private final DockerGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public OpenDockerExecUseCase(
            AgentStore agents, DockerGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.agents = agents;
        this.gateways = gateways;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /**
     * @param command argv, never a shell string: every element is one argument the engine receives
     * @param user the user the process runs as; null or blank means the container's configured user
     * @throws IllegalArgumentException when the container id, argv or user is outside its bounds
     * @throws NullPointerException when the listener or the clock is null
     * @throws com.lightningpom.core.security.AuthorizationException when the caller may not manage Docker in this
     *     tenant
     * @throws com.lightningpom.core.port.AgentUnreachableException when the tenant has no such agent, or it was
     *     revoked
     * @throws com.lightningpom.core.port.DockerRejectedException with {@code NOT_SUPPORTED} when the agent never
     *     advertised Docker, or with the machine's own refusal when it could not open the process
     */
    public DockerExec open(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            String containerId,
            List<String> command,
            String user,
            DockerExecListener listener,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        // The same earlier refusal every Docker use case makes: a null id is the request's own shape, and the
        // wire record below would report it as a missing argument rather than a bad one.
        DockerActionRequest.requireContainerId(containerId);
        // The wire record owns the rest of the bounds (argv, user, well-formed text); running it here refuses the
        // request before a machine is looked up and without repeating the table in a place that can drift.
        new DockerExecOpen(VALIDATION_REQUEST_ID, containerId, command, user);
        Objects.requireNonNull(listener, "listener");
        Objects.requireNonNull(now, "now");

        AgentRecord agent = DockerReadScope.resolve(agents, tenant, agentId);
        DockerExec exec = gateways.openExec(agent, containerId, command, user, listener);
        try {
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    tenant, caller.id(), VERB, AuditTargets.AGENT + agentId, detail(containerId, user, command), now)));
        } catch (RuntimeException unaudited) {
            // The row is the reason this session may exist. A chain that cannot record the open must not leave a
            // terminal running that nobody can find afterwards, so the session is stopped before the failure
            // travels; an audited failure is better than an unaudited success.
            exec.close();
            return Failures.rethrow(unaudited);
        }
        return exec;
    }

    /** The chain line: container, user and a bounded argv summary, never stdin or output. */
    private static String detail(String containerId, String user, List<String> command) {
        String joined = String.join(" ", command);
        boolean truncated = joined.length() > MAX_ARGV_CHARS;
        String argv = truncated ? joined.substring(0, MAX_ARGV_CHARS) + "..." : joined;
        return AuditDetails.of(
                "container",
                containerId,
                "username",
                user == null || user.isBlank() ? "<container-default>" : user,
                "argv",
                argv,
                "truncated",
                truncated);
    }
}
