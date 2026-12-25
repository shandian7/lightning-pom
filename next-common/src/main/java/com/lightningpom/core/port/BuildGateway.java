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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.util.List;

/**
 * How the control plane starts one build on a runner and reads back what it printed.
 *
 * <p>The build session is not a request/answer pair: it is one open frame, any number of chunks and one end,
 * so the gateway hands the caller a listener instead of a future. Chunks are kept by the gateway itself -
 * bounded, per run - because the read that shows an operator a build's output may arrive seconds or minutes
 * after the frame did, and the session that carried it is allowed to end in between.
 *
 * <p>Unlike docker, a runner is not addressed by the caller's URL: the platform picks one. A request may name
 * a runner explicitly; otherwise exactly one connected runner with the {@code build} capability is used, and
 * zero or several is an answer the operator has to resolve (409), never a silent guess.
 *
 * @see <a href="docs/API.md">API contract</a>
 */
public interface BuildGateway {

    /**
     * Resolves the runner this run should use.
     *
     * @param requestedRunnerId the runner the operator named, or null/blank to accept the only connected one
     * @throws com.lightningpom.core.port.BuildRunnerUnavailableException when none, several, or the named one
     *     is not a connected build runner of this tenant
     */
    /**
     * Selects a runner that advertises the capability this repository kind needs. The kind is not a hint: an
     * SVN build is only offered to a session advertising {@code build.svn}, and a git build never needs it.
     */
    AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind);

    /**
     * Registers the listener and sends one open frame. The request id doubles as the run id, so chunks and the
     * end frame are attributed without a second identifier.
     *
     * @throws com.lightningpom.core.port.AgentUnreachableException when the session is gone or the frame could not
     *     be sent; the caller ends the run as unreachable
     */
    void open(AgentRecord runner, BuildOpen request, BuildListener listener);

    /**
     * The container sibling of {@link #open}: same listener, same chunk stream, same one end. Kept as its own
     * method rather than an overload taking an object because the two frames carry different facts, and a
     * signature that accepted either would let a caller send a shell build with an image tag.
     */
    void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener);

    /** The SVN sibling: one frame, the same staged listener and the same chunk stream. */
    void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener);

    /**
     * Asks one runner what revision its SVN URL currently resolves to. It is a request/answer pair,
     * not a build session: the caller blocks for one revision or one platform reason, and no run row, workspace
     * or transcript is involved. The runner must advertise {@code build.svn}.
     *
     * @throws com.lightningpom.core.port.AgentUnreachableException when the named runner holds no live session or
     *     does not answer before the request's own timeout plus a small margin
     */
    SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request);

    /**
     * Asks the machine to stop a run it is executing, correlated so the runner can answer with a
     * {@code STAGE_EXIT_ACK} that names the attempt it stopped. A cancel for a run that already ended is not an
     * error: the end frame is already on its way.
     */
    void cancel(
            AgentId runnerId,
            String requestId,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired);

    /**
     * The chunks this run has printed after {@code after}, in sequence order. Empty when the run is unknown to
     * this instance or its buffer was evicted - the row is the record of the run, this is a convenience view.
     */
    List<BuildLogChunk> chunks(String requestId, long after, int limit);
}
