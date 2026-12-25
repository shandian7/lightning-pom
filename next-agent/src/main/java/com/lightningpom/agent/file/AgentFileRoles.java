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
package com.lightningpom.agent.file;

import com.lightningpom.session.transfer.PartialTransfer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * The two file roles one agent session plays, created from one policy.
 *
 * <p>They are handed over together because they answer to the same {@link FileRoots}: a machine that exposes
 * directories exposes them for both directions, and an agent configured for neither must advertise
 * {@code files} in neither. Keeping them in one object is also what stops the session from ever being in a
 * state where it can receive a file it cannot send, or the reverse — the kind of half-configured agent that
 * fails on the third request instead of the first.
 */
public record AgentFileRoles(
        FilePushReceiver receives,
        FilePullServing serves,
        FileDeleteServing deletes,
        FileBrowseServing browse,
        FileWriteServing writes) {

    public AgentFileRoles {
        Objects.requireNonNull(receives, "receives");
        Objects.requireNonNull(serves, "serves");
        Objects.requireNonNull(deletes, "deletes");
        Objects.requireNonNull(browse, "browse");
        Objects.requireNonNull(writes, "writes");
    }

    /**
     * Both roles over the same roots, with partial files kept under the agent's own data directory and
     * never inside a root it exposes.
     */
    public static AgentFileRoles open(FileRoots roots, Path dataDirectory) {
        return new AgentFileRoles(
                new FilePushReceiver(roots, PartialTransfer.workspaceUnder(dataDirectory)),
                new FilePullServing(roots),
                new FileDeleteServing(roots),
                new FileBrowseServing(roots),
                new FileWriteServing(roots, dataDirectory.resolve("file-backups")));
    }

    /**
     * An agent that has no roots: file transfer is off, and HELLO says so rather than letting a peer find
     * out by sending bytes.
     */
    public static AgentFileRoles disabled() {
        return open(FileRoots.disabled(), Path.of(System.getProperty("java.io.tmpdir")));
    }

    /**
     * The serve-only shape: this process exposes roots to be pulled from and never receives a push.
     *
     * <p>It exists for the build runner, whose artifact root is something the control plane reads and nobody
     * writes through this session. The receiver is built over no roots, so a push that ignores the session's
     * advertised roles is refused by the same path a machine with file transfer off already uses.
     */
    public static AgentFileRoles serving(FileRoots roots, Path dataDirectory) {
        return new AgentFileRoles(
                new FilePushReceiver(FileRoots.disabled(), PartialTransfer.workspaceUnder(dataDirectory)),
                new FilePullServing(roots),
                new FileDeleteServing(FileRoots.disabled()),
                new FileBrowseServing(roots),
                new FileWriteServing(roots, dataDirectory.resolve("file-backups")));
    }

    public boolean advertisesFiles() {
        return receives.canAcceptFiles() || serves.canServeFiles();
    }

    /**
     * The pushes this agent has published, for the heartbeat to carry to the control plane. Only the
     * receive role tracks them: a pull's completion is the platform's own fact, not the agent's.
     */
    public List<String> completedTransferIds() {
        return receives.completedTransferIds();
    }

    /**
     * Called when the session ends, so no half-received file is held open and no pull keeps sending into a
     * socket that is gone.
     */
    public void sessionEnded() {
        receives.sessionEnded();
        serves.sessionEnded();
    }

    public int sweepExpired(Instant now) {
        return receives.sweep(now);
    }
}
