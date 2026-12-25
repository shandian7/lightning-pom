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
import com.lightningpom.protocol.DockerPullProgress;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each in-flight pull has reported, so a caller can watch one without holding the HTTP request open.
 *
 * <p>In memory on purpose: a pull is bound to the live session that carries it, and that session already
 * lives on one instance. A row in the database would survive a restart that the pull itself did not, and
 * would answer "still running" for work no machine is doing.
 *
 * <p>Only the newest state per pull is kept, and terminal entries are dropped an hour after they stopped
 * moving. A progress frame for a pull this instance does not hold - another instance asked, or the entry was
 * pruned - is ignored rather than recreated, because a state assembled from a late tick would be a lie.
 */
public final class DockerPullRegistry {

    public enum State {
        RUNNING,
        SUCCEEDED,
        FAILED
    }

    /** One pull as the last frame left it. {@code total} is zero until the engine has reported a size. */
    public record PullView(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String image,
            State state,
            String status,
            long current,
            long total,
            String reason,
            Instant updatedAt) {}

    private static final Duration RETENTION = Duration.ofHours(1);

    /**
     * A RUNNING entry that has not moved for this long is not running. The gateway gives up at fifteen minutes and
     * the agent's own pull ceiling is the same, so half an hour without a tick is a lost worker, not a slow layer.
     * Without this, a submit that was accepted and then died left a row answering RUNNING forever - the exact answer
     * the class note says it must never give.
     */
    private static final Duration RUNNING_MAX = Duration.ofMinutes(30);

    /** A ceiling on live entries: one account cannot turn the map into an unbounded allocation. */
    private static final int MAX_PULLS = 500;

    private final Map<UUID, PullView> pulls = new ConcurrentHashMap<>();

    public void start(UUID id, TenantId tenant, AgentId agent, String image, Instant now) {
        prune(now);
        if (pulls.size() >= MAX_PULLS) {
            throw new IllegalArgumentException(
                    "the pull registry holds " + MAX_PULLS + " entries; wait for one to finish");
        }
        pulls.put(id, new PullView(id, tenant, agent, image, State.RUNNING, "", 0, 0, null, now));
    }

    /** The pull already running for this image on this machine, so a second POST observes it instead of racing it. */
    public Optional<PullView> findRunning(TenantId tenant, AgentId agent, String image, Instant now) {
        prune(now);
        return pulls.values().stream()
                .filter(view -> view.state() == State.RUNNING)
                .filter(view -> view.tenant().equals(tenant) && view.agent().equals(agent))
                .filter(view -> view.image().equals(image))
                .findFirst();
    }

    public void progress(UUID id, DockerPullProgress progress, Instant now) {
        pulls.computeIfPresent(
                id,
                (key, current) -> current.state() == State.RUNNING
                        ? new PullView(
                                current.id(),
                                current.tenant(),
                                current.agent(),
                                current.image(),
                                State.RUNNING,
                                progress.status(),
                                progress.current(),
                                progress.total(),
                                null,
                                now)
                        : current);
    }

    public void succeed(UUID id, Instant now) {
        finish(id, State.SUCCEEDED, null, now);
    }

    public void fail(UUID id, String reason, Instant now) {
        finish(id, State.FAILED, reason, now);
    }

    public Optional<PullView> find(TenantId tenant, AgentId agent, UUID id, Instant now) {
        prune(now);
        return Optional.ofNullable(pulls.get(id))
                .filter(view -> view.tenant().equals(tenant) && view.agent().equals(agent));
    }

    private void finish(UUID id, State state, String reason, Instant now) {
        pulls.computeIfPresent(
                id,
                (key, current) -> current.state() == State.RUNNING
                        ? new PullView(
                                current.id(),
                                current.tenant(),
                                current.agent(),
                                current.image(),
                                state,
                                current.status(),
                                current.current(),
                                current.total(),
                                reason,
                                now)
                        : current);
    }

    private void prune(Instant now) {
        Instant staleTerminal = now.minus(RETENTION);
        Instant staleRunning = now.minus(RUNNING_MAX);
        pulls.entrySet()
                .removeIf(entry -> entry.getValue().state() == State.RUNNING
                        ? entry.getValue().updatedAt().isBefore(staleRunning)
                        : entry.getValue().updatedAt().isBefore(staleTerminal));
    }
}
