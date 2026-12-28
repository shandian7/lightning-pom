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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.controlplane.docker.DockerExecNotFoundException;
import com.lightningpom.asset.controlplane.docker.DockerExecRegistry;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The application boundary for one interactive exec session: the five routes that start it, poll it, type into
 * it, close its stdin and cancel it.
 *
 * <p>The registry that holds a session's output is an in-memory adapter. This class is what keeps it from
 * becoming the HTTP contract: the route answers {@link ExecView}, whose components are chosen one by one, and a
 * chunk's stream is a name a client can branch on rather than the protocol enum serialized by accident.
 *
 * <p>Opening is the only call that reaches a use case. It writes the one {@code docker.exec} audit row after the
 * gateway accepted, and it already scopes the machine to the caller's tenant. The other four routes have no use
 * case of their own, so this class repeats the same {@link OpenDockerExecUseCase#ACTION} check they would have
 * made: a session's output is at least as sensitive as the argv that started it. Every lookup is scoped by
 * tenant, machine and container, and an id outside that tuple is answered exactly like an absent one (404).
 *
 * <p>Reads are not audited; input and output never reach the chain. That is the decision the exec design
 * records, not an omission.
 */
@Component
public final class DockerExecApplicationService {

    /**
     * The request id used to run the input record's own checks before one is minted. The record validates the
     * text too, so this is any well-formed placeholder; it never reaches a session.
     */
    private static final String VALIDATION_REQUEST_ID = "validate-exec-input";

    private final OpenDockerExecUseCase open;
    private final DockerExecRegistry registry;
    private final Clock clock;

    public DockerExecApplicationService(OpenDockerExecUseCase open, DockerExecRegistry registry, Clock clock) {
        this.open = open;
        this.registry = registry;
        this.clock = clock;
    }

    /**
     * Reserves the entry, asks the machine to open the process, and attaches the returned handle. The entry exists
     * before the request so an output or exit that arrives while {@code open} is still returning has somewhere to
     * go; a refusal removes it again, because an entry nobody can reach would answer "running" forever.
     *
     * @throws IllegalArgumentException when the argv or user is outside the wire record's bounds
     * @throws com.lightningpom.core.security.AuthorizationException when the caller may not manage Docker
     * @throws com.lightningpom.core.port.DockerRejectedException with the machine's own reason when it refused
     */
    public UUID start(
            Principal caller, TenantId tenant, AgentId agentId, String containerId, List<String> command, String user) {
        RoleBasedAuthorizer.require(caller, OpenDockerExecUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, OpenDockerExecUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        if (command == null) {
            // The use case's wire record turns a null list into an NPE, which is a 500 on the HTTP face; the
            // request's shape is the caller's mistake and belongs to the 400 family.
            throw new IllegalArgumentException("command must name at least one argument");
        }
        Instant now = clock.instant();
        UUID execId = registry.create(tenant, agentId, containerId, now);
        DockerExecListener listener = new DockerExecListener() {
            @Override
            public void output(DockerExecStream stream, String text) {
                registry.append(execId, stream, text, clock.instant());
            }

            @Override
            public void exit(int exitCode) {
                registry.exit(execId, exitCode, clock.instant());
            }

            @Override
            public void failed(String reason) {
                registry.fail(execId, reason, clock.instant());
            }
        };
        try {
            DockerExec exec = open.open(caller, tenant, agentId, containerId, command, user, listener, now);
            registry.attach(execId, exec, clock.instant());
            return execId;
        } catch (RuntimeException refused) {
            registry.remove(execId);
            return Failures.rethrow(refused);
        }
    }

    /** One session's chunks after {@code after}, plus its terminal facts. Unknown or out-of-scope ids are 404. */
    public ExecView view(
            Principal caller, TenantId tenant, AgentId agentId, String containerId, String execId, long after) {
        RoleBasedAuthorizer.require(caller, OpenDockerExecUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, OpenDockerExecUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        if (after < 0) {
            throw new IllegalArgumentException("after must be zero or greater");
        }
        DockerExecRegistry.ExecView view = registry.view(
                        tenant, agentId, containerId, execId(execId), after, clock.instant())
                .orElseThrow(DockerExecApplicationService::notFound);
        return ExecView.of(view);
    }

    /** Writes one text to the process's stdin. A session that already ended accepts and drops it. */
    public void input(
            Principal caller, TenantId tenant, AgentId agentId, String containerId, String execId, String text) {
        RoleBasedAuthorizer.require(caller, OpenDockerExecUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, OpenDockerExecUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        UUID id = execId(execId);
        if (text == null) {
            throw new IllegalArgumentException("text is required");
        }
        // The wire record owns the text bounds; running its checks here refuses an empty or over-long text
        // before the registry or the machine is touched, and without repeating the numbers.
        new DockerExecInput(VALIDATION_REQUEST_ID, text);
        if (!registry.input(tenant, agentId, containerId, id, text)) {
            throw notFound();
        }
    }

    /** Closes stdin, which is an end of input rather than an end of the process. */
    public void closeInput(Principal caller, TenantId tenant, AgentId agentId, String containerId, String execId) {
        RoleBasedAuthorizer.require(caller, OpenDockerExecUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, OpenDockerExecUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        if (!registry.closeInput(tenant, agentId, containerId, execId(execId))) {
            throw notFound();
        }
    }

    /** Ends the session; the view reports {@code failed=CANCELLED} immediately, whether or not an exit follows. */
    public void cancel(Principal caller, TenantId tenant, AgentId agentId, String containerId, String execId) {
        RoleBasedAuthorizer.require(caller, OpenDockerExecUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, OpenDockerExecUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        if (!registry.cancel(tenant, agentId, containerId, execId(execId), clock.instant())) {
            throw notFound();
        }
    }

    /**
     * The path segment as an id. A malformed id is an absent session rather than a 400: the answer must not tell
     * a caller that a well-formed id would have been readable, and the contract promises 404 for an unknown one.
     */
    private static UUID execId(String text) {
        if (text == null || text.isBlank()) {
            throw notFound();
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException _) {
            throw notFound();
        }
    }

    private static DockerExecNotFoundException notFound() {
        return new DockerExecNotFoundException("no such exec session for this agent");
    }

    /**
     * A session as the HTTP face answers it. {@code exitCode} is null until the process exited; {@code failed} is
     * null until the session failed or was cancelled; {@code running} is false once either terminal is known.
     */
    public record ExecView(List<ChunkView> chunks, Integer exitCode, String failed, boolean running) {

        static ExecView of(DockerExecRegistry.ExecView view) {
            return new ExecView(
                    view.chunks().stream().map(ChunkView::of).toList(), view.exitCode(), view.failed(), view.running());
        }
    }

    /** One chunk with its session-local sequence, the pipe it came from, and its text. */
    public record ChunkView(long seq, String stream, String text) {

        static ChunkView of(DockerExecRegistry.Chunk chunk) {
            return new ChunkView(chunk.seq(), chunk.stream().name(), chunk.text());
        }
    }
}
