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

    record Task(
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

        public TaskMetadata metadata() {
            return new TaskMetadata(id, tenant, agent, type, sessionId, generation);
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
