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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunExecution;
import com.lightningpom.core.command.CommandRunIdentity;
import com.lightningpom.core.command.CommandRunOutput;
import com.lightningpom.core.command.CommandRunProof;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandRunStatusInfo;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One asynchronous run of a command or a script. The row is the record; the digest and byte count are the
 * command channel's summary, not the output text.
 *
 * <p>{@code scriptId} is null for a raw command dispatch. {@code commandId} is the id the abort and running
 * mirror already understand. {@code failureReason} is only set on {@link CommandRunStatus#FAILED}, and the
 * terminal row always carries {@code finishedAt}.
 *
 * <p>The trailing seven fields are the execution proof the machine reported: which rulebook decided, which
 * root and relative directory were actually used, the names and digest of the environment the child saw,
 * and for a refused command the code and field it named. They are nullable because a run written before
 * the machine could report them (or before this column existed) answers "no proof", not "a clean run" -
 * and {@code environmentDropped} is not evidence of what happened, only that the overlay never applied.
 *
 * <p>The 26 flat components are grouped into identity, status, output, execution and proof; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record CommandRun(
        CommandRunIdentity identity,
        CommandRunStatusInfo runStatus,
        CommandRunOutput output,
        CommandRunExecution execution,
        CommandRunProof proof) {

    /** A non-zero exit is the only failure that carries an exit code; the other reasons are transport facts. */
    public static final String EXIT_CODE = "EXIT_CODE";

    /** The heartbeat said the machine is no longer running it, and no result arrived. */
    public static final String RESULT_LOST = "RESULT_LOST";

    /** No live session, or the machine was revoked between the row and the dispatch. */
    public static final String AGENT_UNREACHABLE = "AGENT_UNREACHABLE";

    /** Any other runtime failure on the dispatch path. */
    public static final String ERROR = "ERROR";

    /**
     * The machine refused to run the command, and said why. The reason follows the prefix, so a reader can
     * tell "the machine would not run this" from "the machine could not be reached" without parsing prose.
     */
    public static final String POLICY_REFUSED = "POLICY_REFUSED:";

    /** The machine never advertised {@code exec.policy}, so the control plane refused to send a V2 frame. */
    public static final String AGENT_POLICY_UNSUPPORTED = "AGENT_POLICY_UNSUPPORTED";

    /** The shape every caller that does not track the environment entitlement keeps. */
    public CommandRun(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String actor,
            String commandId,
            UUID scriptId,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt) {
        this(
                id,
                tenant,
                agent,
                actor,
                commandId,
                scriptId,
                status,
                failureReason,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                outputIncomplete,
                createdAt,
                startedAt,
                finishedAt,
                false,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    /**
     * A row the dispatch path writes, still carrying {@code environmentDropped} but no execution proof: the
     * machine has not answered yet when the row is created, so what it will say is not known here.
     */
    public CommandRun(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String actor,
            String commandId,
            UUID scriptId,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt,
            boolean environmentDropped) {
        this(
                id,
                tenant,
                agent,
                actor,
                commandId,
                scriptId,
                status,
                failureReason,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                outputIncomplete,
                createdAt,
                startedAt,
                finishedAt,
                environmentDropped,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    public CommandRun(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String actor,
            String commandId,
            UUID scriptId,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt,
            boolean environmentDropped,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField) {
        this(
                new CommandRunIdentity(id, tenant, agent, actor, commandId, scriptId),
                new CommandRunStatusInfo(status, failureReason, exitCode),
                new CommandRunOutput(stdoutSha256, stdoutBytes, stderrSha256, stderrBytes, truncated, outputIncomplete),
                new CommandRunExecution(createdAt, startedAt, finishedAt),
                new CommandRunProof(
                        environmentDropped,
                        policyId,
                        cwdRootId,
                        cwdRelative,
                        envNames,
                        envSha256,
                        refusalCode,
                        refusalField));
    }

    public CommandRun {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(runStatus, "runStatus");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(execution, "execution");
        Objects.requireNonNull(proof, "proof");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.agent(), "agent");
        Objects.requireNonNull(identity.actor(), "actor");
        Objects.requireNonNull(identity.commandId(), "commandId");
        Objects.requireNonNull(runStatus.status(), "status");
        Objects.requireNonNull(execution.createdAt(), "createdAt");
        List<String> envNames = proof.envNames() == null
                ? List.of()
                : proof.envNames().stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList();
        proof = new CommandRunProof(
                proof.environmentDropped(),
                proof.policyId(),
                proof.cwdRootId(),
                proof.cwdRelative(),
                envNames,
                proof.envSha256(),
                proof.refusalCode(),
                proof.refusalField());
        if (runStatus.status().isTerminal() && execution.finishedAt() == null) {
            throw new IllegalArgumentException("a terminal run needs finishedAt");
        }
        if (!runStatus.status().isTerminal() && execution.finishedAt() != null) {
            throw new IllegalArgumentException("a non-terminal run cannot have finishedAt");
        }
        if ((runStatus.status() == CommandRunStatus.SUCCEEDED
                        || runStatus.status() == CommandRunStatus.ABORTED
                        || runStatus.status() == CommandRunStatus.TIMED_OUT)
                && runStatus.failureReason() != null) {
            throw new IllegalArgumentException(runStatus.status() + " does not carry a failure reason");
        }
        if (runStatus.status() == CommandRunStatus.FAILED
                && (runStatus.failureReason() == null
                        || runStatus.failureReason().isBlank())) {
            throw new IllegalArgumentException("a failed run needs a failure reason");
        }
    }

    public UUID id() {
        return identity.id();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public AgentId agent() {
        return identity.agent();
    }

    public String actor() {
        return identity.actor();
    }

    public String commandId() {
        return identity.commandId();
    }

    public UUID scriptId() {
        return identity.scriptId();
    }

    public CommandRunStatus status() {
        return runStatus.status();
    }

    public String failureReason() {
        return runStatus.failureReason();
    }

    public Integer exitCode() {
        return runStatus.exitCode();
    }

    public String stdoutSha256() {
        return output.stdoutSha256();
    }

    public int stdoutBytes() {
        return output.stdoutBytes();
    }

    public String stderrSha256() {
        return output.stderrSha256();
    }

    public int stderrBytes() {
        return output.stderrBytes();
    }

    public boolean truncated() {
        return output.truncated();
    }

    public boolean outputIncomplete() {
        return output.outputIncomplete();
    }

    public Instant createdAt() {
        return execution.createdAt();
    }

    public Instant startedAt() {
        return execution.startedAt();
    }

    public Instant finishedAt() {
        return execution.finishedAt();
    }

    public boolean environmentDropped() {
        return proof.environmentDropped();
    }

    public String policyId() {
        return proof.policyId();
    }

    public String cwdRootId() {
        return proof.cwdRootId();
    }

    public String cwdRelative() {
        return proof.cwdRelative();
    }

    public List<String> envNames() {
        return proof.envNames();
    }

    public String envSha256() {
        return proof.envSha256();
    }

    public String refusalCode() {
        return proof.refusalCode();
    }

    public String refusalField() {
        return proof.refusalField();
    }

    /** The terminal event's sequence number, or 0 while the run is still in flight. */
    public long terminalSequence() {
        return execution.finishedAt() == null ? 0L : CommandRunEvent.TERMINAL_SEQUENCE;
    }
}
