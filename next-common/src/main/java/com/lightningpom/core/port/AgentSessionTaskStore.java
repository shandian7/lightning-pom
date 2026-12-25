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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Shared cluster work for the instance that owns an agent socket. */
public interface AgentSessionTaskStore {

    enum Type {
        DISPATCH,
        DISCONNECT
    }

    enum State {
        PENDING,
        LEASED,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    enum FailureKind {
        AGENT_UNREACHABLE,
        COMMAND_TIMED_OUT,
        RESULT_LOST,
        ERROR,
        /** The machine answered and refused; the sealed result carries its code, field and reason. */
        REFUSED,
        /** The machine predates the execution policy the command needs; no command was sent. */
        POLICY_UNSUPPORTED
    }

    record TaskMetadata(UUID id, TenantId tenant, AgentId agent, Type type, String sessionId, long generation) {}

    record NewTask(
            UUID id,
            TenantId tenant,
            AgentId agent,
            Type type,
            String originInstanceId,
            String targetInstanceId,
            String sessionId,
            long generation,
            int priority,
            SealedSecret payload,
            Instant createdAt,
            Instant dueAt) {}

    @SuppressWarnings("PMD.ExcessiveParameterList")
    record Task(TaskIdentity identity, TaskLeaseInfo lease, TaskPayload content, TaskTiming timing) {

        public Task {
            java.util.Objects.requireNonNull(identity, "identity");
            java.util.Objects.requireNonNull(lease, "lease");
            java.util.Objects.requireNonNull(content, "payload");
            java.util.Objects.requireNonNull(timing, "timing");
        }

        public Task(
                UUID id,
                TenantId tenant,
                AgentId agent,
                Type type,
                String originInstanceId,
                String targetInstanceId,
                String sessionId,
                long generation,
                State state,
                int priority,
                SealedSecret payload,
                SealedSecret result,
                FailureKind failure,
                Instant createdAt,
                Instant dueAt,
                Instant leaseUntil,
                Instant finishedAt) {
            this(
                    new TaskIdentity(id, tenant, agent, type, originInstanceId, targetInstanceId),
                    new TaskLeaseInfo(sessionId, generation, state, priority),
                    new TaskPayload(payload, result, failure),
                    new TaskTiming(createdAt, dueAt, leaseUntil, finishedAt));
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

        public Type type() {
            return identity.type();
        }

        public String originInstanceId() {
            return identity.originInstanceId();
        }

        public String targetInstanceId() {
            return identity.targetInstanceId();
        }

        public String sessionId() {
            return lease.sessionId();
        }

        public long generation() {
            return lease.generation();
        }

        public State state() {
            return lease.state();
        }

        public int priority() {
            return lease.priority();
        }

        public SealedSecret payload() {
            return content.payload();
        }

        public SealedSecret result() {
            return content.result();
        }

        public FailureKind failure() {
            return content.failure();
        }

        public Instant createdAt() {
            return timing.createdAt();
        }

        public Instant dueAt() {
            return timing.dueAt();
        }

        public Instant leaseUntil() {
            return timing.leaseUntil();
        }

        public Instant finishedAt() {
            return timing.finishedAt();
        }

        public TaskMetadata metadata() {
            return new TaskMetadata(
                    identity.id(),
                    identity.tenant(),
                    identity.agent(),
                    identity.type(),
                    lease.sessionId(),
                    lease.generation());
        }
    }

    UUID enqueue(NewTask task);

    Optional<Task> find(UUID id);

    List<Task> dueForOwner(String ownerInstanceId, Instant now, int limit);

    boolean claim(UUID id, String ownerInstanceId, Instant now, Instant leaseUntil);

    /** Keeps a long dispatch inside its owner window while the owner is still alive. */
    boolean renewLease(UUID id, String ownerInstanceId, Instant leaseUntil);

    boolean succeed(UUID id, String ownerInstanceId, SealedSecret result, Instant finishedAt);

    boolean fail(UUID id, String ownerInstanceId, FailureKind failure, Instant finishedAt);

    /**
     * The failure form that carries one sealed payload for the origin to rebuild the same answer the local
     * path throws - a machine's refusal keeps its code, field and reason across instances instead of arriving
     * as a bare kind. Implementations that keep no payload may answer through the three-argument form.
     */
    default boolean fail(
            UUID id, String ownerInstanceId, FailureKind failure, SealedSecret detail, Instant finishedAt) {
        return fail(id, ownerInstanceId, failure, finishedAt);
    }

    boolean cancelIfPending(UUID id, Instant now);

    List<Task> terminalForOrigin(String originInstanceId, int limit);

    void acknowledge(UUID id);

    int expire(Instant now);

    int sweep(Instant cutoff);
}
