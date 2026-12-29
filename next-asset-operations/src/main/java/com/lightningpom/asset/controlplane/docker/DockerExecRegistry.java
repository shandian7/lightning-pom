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
package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.protocol.DockerExecStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each open exec session has reported, so a caller can watch one by polling instead of holding a socket open.
 *
 * <p>In memory on purpose, for the same reason {@link DockerPullRegistry} is: a session is bound to the live
 * agent connection that carries it, and that connection already lives on one instance. A row in the database
 * would survive a restart that the process itself did not.
 *
 * <p>The listener that feeds this registry runs on the agent session's reader thread. Every method that the
 * listener calls therefore does bounded work under one short monitor and returns; it never waits for an HTTP
 * client. A client that falls behind is not allowed to grow this registry without limit: at
 * {@value #DEFAULT_MAX_CHUNKS} chunks or {@value #DEFAULT_MAX_BYTES} bytes the session is ended with an explicit
 * {@link #SLOW_CONSUMER} failure and its handle is closed, so the machine stops working for a reader that is not
 * reading. The chunks that were accepted before the bound are kept, so the answer contains everything the
 * platform took and then the one sentence that says why the rest is not coming.
 *
 * <p>Output chunks carry a session-local sequence number starting at one. {@link #view} answers only chunks after
 * a caller-supplied sequence, which is what makes REST polling incremental rather than a re-read of the whole
 * transcript. A terminal session is kept for an hour and then pruned; input or close after it ended is dropped
 * rather than refused, because a process that exits while the operator is typing is ordinary.
 */
public final class DockerExecRegistry {

    /** The code a client reads when this platform, not the engine, ended the session because it fell behind. */
    public static final String SLOW_CONSUMER = "SLOW_CONSUMER";

    /** The code a client reads after the operator cancelled the session with {@code DELETE}. */
    public static final String CANCELLED = "CANCELLED";

    /** Two thousand protocol chunks is at most about thirty-two megabytes; the byte bound is the real ceiling. */
    static final int DEFAULT_MAX_CHUNKS = 2_000;

    /** One mebibyte of accepted output per session. */
    static final long DEFAULT_MAX_BYTES = 1024L * 1024L;

    static final Duration RETENTION = Duration.ofHours(1);

    /** A ceiling on running sessions across every tenant: the map is one allocation nobody unbounds. */
    static final int MAX_RUNNING_SESSIONS = 500;

    /**
     * The per-tenant half of that ceiling. A global cap alone lets one tenant open all 500 and make every
     * other tenant's exec answer busy - a cross-tenant outage bought with one account. Fifty concurrent
     * execs is more than one tenant's operators can be typing into at once, and the global cap still holds.
     */
    static final int MAX_RUNNING_SESSIONS_PER_TENANT = 50;

    /**
     * How long a running session may sit untouched before the registry ends it on its own. This is the
     * backstop for a client that vanished without cancelling: the agent's one exec slot stays taken until
     * the process exits on its own - which an interactive shell may never do - and a pane that lost the
     * session id has nothing left to cancel it with. One idle day is far past any operator's typing
     * latency and short enough that a restart clears it overnight.
     */
    static final Duration RUNNING_IDLE_LIMIT = Duration.ofHours(24);

    /** The code a client reads when the registry ended a running session for idling past the limit. */
    public static final String IDLE_CLOSED = "IDLE_CLOSED";

    /** One accepted slice of output. {@code seq} starts at one and is monotonic within one session. */
    public record Chunk(long seq, DockerExecStream stream, String text) {}

    /**
     * One session as the last event left it. {@code chunks} holds only the slices after the caller's
     * {@code afterSeq}; {@code exitCode} is null until the process exited, and {@code failed} is null until the
     * session failed or was cancelled.
     */
    public record ExecView(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String containerId,
            List<Chunk> chunks,
            Integer exitCode,
            String failed,
            boolean running,
            Instant updatedAt) {}

    private final Map<UUID, DockerExecEntry> sessions = new ConcurrentHashMap<>();
    private final int maxChunks;
    private final long maxBytes;

    public DockerExecRegistry() {
        this(DEFAULT_MAX_CHUNKS, DEFAULT_MAX_BYTES);
    }

    /**
     * The bounds are injectable so a test can reach them without writing a megabyte; production always uses the
     * defaults above.
     */
    DockerExecRegistry(int maxChunks, long maxBytes) {
        if (maxChunks < 1) {
            throw new IllegalArgumentException("maxChunks must be at least 1, got " + maxChunks);
        }
        if (maxBytes < 1) {
            throw new IllegalArgumentException("maxBytes must be at least 1, got " + maxBytes);
        }
        this.maxChunks = maxChunks;
        this.maxBytes = maxBytes;
    }

    /**
     * Reserves one entry before the machine is asked to open the process. The id is minted here rather than by a
     * caller so the entry and the handle cannot disagree about which session they belong to.
     */
    public UUID create(TenantId tenant, AgentId agent, String containerId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(containerId, "containerId");
        Objects.requireNonNull(now, "now");
        DockerExecHousekeeping.prune(sessions, now);
        int[] counts = DockerExecHousekeeping.runningSessions(sessions, tenant);
        if (counts[0] >= MAX_RUNNING_SESSIONS) {
            throw new DockerExecCapacityException("the exec registry holds " + MAX_RUNNING_SESSIONS
                    + " running sessions; wait for one to finish or age out");
        }
        if (counts[1] >= MAX_RUNNING_SESSIONS_PER_TENANT) {
            throw new DockerExecCapacityException("this tenant holds " + MAX_RUNNING_SESSIONS_PER_TENANT
                    + " running exec sessions; wait for one to finish or age out");
        }
        UUID id = UUID.randomUUID();
        sessions.put(id, new DockerExecEntry(id, tenant, agent, containerId, now));
        return id;
    }

    /**
     * Takes the handle the open returned. A terminal that arrived before the handle did is not lost: the entry is
     * already finished, so the handle is closed here instead of being attached to a session nobody can end.
     */
    public void attach(UUID id, DockerExec handle, Instant now) {
        Objects.requireNonNull(handle, "handle");
        Objects.requireNonNull(now, "now");
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            DockerExecSupport.closeQuietly(handle);
            return;
        }
        boolean attached = false;
        synchronized (entry) {
            if (entry.running && entry.handle == null) {
                entry.handle = handle;
                entry.updatedAt = now;
                attached = true;
            }
        }
        if (!attached) {
            DockerExecSupport.closeQuietly(handle);
        }
    }

    /**
     * Accepts one output slice from the session's reader thread. Returns false when the slice was dropped because
     * the session already ended or this slice would cross the buffer bound. A slow consumer's detached handle
     * is closed asynchronously on a virtual thread; PMD cannot follow that close.
     */
    @SuppressWarnings("PMD.CloseResource")
    public boolean append(UUID id, DockerExecStream stream, String text, Instant now) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int bytes = DockerExecSupport.utf8Length(text);
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            return false;
        }
        DockerExec close = null;
        boolean accepted;
        synchronized (entry) {
            if (!entry.running) {
                return false;
            }
            if (entry.chunks.size() >= maxChunks || entry.bytes + bytes > maxBytes) {
                entry.failed = SLOW_CONSUMER;
                entry.running = false;
                entry.updatedAt = now;
                close = entry.handle;
                accepted = false;
            } else {
                entry.seq++;
                entry.chunks.add(new Chunk(entry.seq, stream, text));
                entry.bytes += bytes;
                entry.updatedAt = now;
                accepted = true;
            }
        }
        DockerExec handleToClose = close;
        if (handleToClose != null) {
            // The listener is the session's reader thread; closing a transport handle can wait on a socket, so it
            // happens on its own virtual thread. The pump in the log path does the same for the same reason.
            Thread.ofVirtual()
                    .name("docker-exec-slow-consumer")
                    .start(() -> DockerExecSupport.closeQuietly(handleToClose));
        }
        return accepted;
    }

    /** Marks the one exit this session will ever report; a second terminal is ignored. */
    public boolean exit(UUID id, int exitCode, Instant now) {
        Objects.requireNonNull(now, "now");
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            if (!entry.running) {
                return false;
            }
            entry.exitCode = exitCode;
            entry.running = false;
            entry.updatedAt = now;
            return true;
        }
    }

    /** Marks the one failure this session will ever report; a second terminal is ignored. */
    public boolean fail(UUID id, String reason, Instant now) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(now, "now");
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            if (!entry.running) {
                return false;
            }
            entry.failed = reason;
            entry.running = false;
            entry.updatedAt = now;
            return true;
        }
    }

    /**
     * One session's newest state, scoped to the caller's tenant, machine and container. A session held by
     * another tenant, another agent or another container is indistinguishable from an absent one.
     */
    public Optional<ExecView> view(
            TenantId tenant, AgentId agent, String containerId, UUID id, long afterSeq, Instant now) {
        DockerExecHousekeeping.prune(sessions, now);
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            return Optional.empty();
        }
        synchronized (entry) {
            if (!entry.matches(tenant, agent, containerId)) {
                return Optional.empty();
            }
            List<Chunk> chunks = new ArrayList<>();
            for (Chunk chunk : entry.chunks) {
                if (chunk.seq() > afterSeq) {
                    chunks.add(chunk);
                }
            }
            return Optional.of(new ExecView(
                    entry.id,
                    entry.tenant,
                    entry.agent,
                    entry.containerId,
                    List.copyOf(chunks),
                    entry.exitCode,
                    entry.failed,
                    entry.running,
                    entry.updatedAt));
        }
    }

    /**
     * Writes one already-validated text to stdin. An entry that already ended is not an error - the text is
     * dropped, exactly as the handle drops it - but an id outside the caller's scope answers false so the route
     * can say 404. The handle snapshot is borrowed from the entry; closing it here would end the session.
     */
    @SuppressWarnings("PMD.CloseResource")
    public boolean input(TenantId tenant, AgentId agent, String containerId, UUID id, String text) {
        DockerExecEntry entry = scoped(tenant, agent, containerId, id);
        if (entry == null) {
            return false;
        }
        DockerExec handle;
        synchronized (entry) {
            handle = entry.running ? entry.handle : null;
        }
        if (handle != null) {
            handle.input(text);
        }
        return true;
    }

    /**
     * Closes stdin without ending the process; an ended session accepts and drops it. The handle snapshot is
     * borrowed from the entry and its close belongs to the session lifecycle.
     */
    @SuppressWarnings("PMD.CloseResource")
    public boolean closeInput(TenantId tenant, AgentId agent, String containerId, UUID id) {
        DockerExecEntry entry = scoped(tenant, agent, containerId, id);
        if (entry == null) {
            return false;
        }
        DockerExec handle;
        synchronized (entry) {
            handle = entry.running ? entry.handle : null;
        }
        if (handle != null) {
            handle.closeInput();
        }
        return true;
    }

    /**
     * Ends the session on the caller's behalf. The entry is terminal immediately, because a client that asked
     * for a cancel should never poll a session this instance has already decided is over; the machine's own exit
     * frame, if one still arrives, is dropped. The detached handle is closed asynchronously on a virtual thread;
     * PMD cannot follow that close.
     */
    @SuppressWarnings("PMD.CloseResource")
    public boolean cancel(TenantId tenant, AgentId agent, String containerId, UUID id, Instant now) {
        Objects.requireNonNull(now, "now");
        DockerExecEntry entry = scoped(tenant, agent, containerId, id);
        if (entry == null) {
            return false;
        }
        DockerExec close = null;
        synchronized (entry) {
            if (entry.running) {
                entry.running = false;
                entry.failed = CANCELLED;
                entry.updatedAt = now;
                close = entry.handle;
                entry.handle = null;
            }
        }
        DockerExec handleToClose = close;
        if (handleToClose != null) {
            // The same rule append states: closing a transport handle can wait on a socket, and this
            // thread belongs to an HTTP request - the close happens on its own virtual thread instead.
            Thread.ofVirtual()
                    .name("docker-exec-cancel-close")
                    .start(() -> DockerExecSupport.closeQuietly(handleToClose));
        }
        return true;
    }

    /**
     * Forgets one entry and releases its handle; used by the application service when an open fails. The
     * release goes through DockerExecSupport.closeQuietly, which PMD does not follow.
     */
    @SuppressWarnings("PMD.CloseResource")
    public void remove(UUID id) {
        DockerExecEntry removed = sessions.remove(id);
        if (removed == null) {
            return;
        }
        DockerExec close;
        synchronized (removed) {
            close = removed.handle;
            removed.handle = null;
            removed.running = false;
        }
        DockerExecSupport.closeQuietly(close);
    }

    private DockerExecEntry scoped(TenantId tenant, AgentId agent, String containerId, UUID id) {
        DockerExecEntry entry = sessions.get(id);
        if (entry == null) {
            return null;
        }
        synchronized (entry) {
            return entry.matches(tenant, agent, containerId) ? entry : null;
        }
    }
}
