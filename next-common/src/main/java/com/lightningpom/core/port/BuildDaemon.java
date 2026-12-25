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

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.protocol.BuildLogStream;
import java.util.function.BooleanSupplier;

/**
 * The build execution surface running on the runner machine: a system git, a shell, and a workspace root.
 *
 * <p>One port for the whole long task, shaped like the container-log stream rather than the command channel:
 * {@link #run} blocks until the build ends, reports output as it is written, and is not subject to the
 * synchronous command channel's ten-minute ceiling. The control plane never learns that a git binary exists;
 * the answer is also what the runner advertises as the {@code build} capability - a promise backed by code
 * that can clone and execute, not by a jar on the classpath.
 *
 * @see <a href="docs/API.md">API contract</a>
 */
public interface BuildDaemon {

    /** One slice of the build's output, in the order the process wrote it. */
    interface Output {
        void line(BuildLogStream stream, String text);
    }

    /**
     * Clones the repository at the branch into a fresh workspace and runs the command there, streaming both
     * pipes until the command exits. The answer is the command's exit code plus the commit the clone landed on;
     * a non-zero code is a normal build failure the operator reads, not an exception.
     *
     * <p>When the job names an expected commit and the clone's HEAD is that commit, the command is not run at
     * all and the answer says so - the build-only-changed-heads rule lives here, at the machine that can see
     * what it checked out, rather than in a second remote read on the control plane.
     *
     * <p>The workspace is {@code <root>/<configId>/<buildNo>/source}, cleared before the clone: a build
     * starts from what the repository says, not from what the last build left behind. The credential is
     * presented to git through a temporary helper and removed when the build ends, whatever ended it.
     *
     * @param cancelled the control plane's stop signal; polled while the clone runs and while the command
     *     waits, so a build it gave up on does not keep this machine busy until the socket dies
     * @throws BuildFailedException with a platform reason code when no command exit exists to report: the
     *     machine has no git, the clone failed, the workspace could not be prepared, the deadline killed the
     *     build, or the control plane cancelled it. A failure after the clone also carries the commit it failed
     *     on.
     */
    BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled);

    /**
     * Whether this daemon can also build container images. False for the shell-only shape; the
     * runner answers true only when its engine probe reached a daemon at startup, so the capability means the
     * engine answered rather than that a jar is on the classpath.
     */
    default boolean supportsDocker() {
        return false;
    }

    /** Whether this daemon has a system svn client that answered its startup probe. */
    default boolean supportsSvn() {
        return false;
    }

    /**
     * The SVN sibling: check out {@code SvnBuildJob.repositoryUrl} at its revision into the same workspace and
     * run the same shell command. The default is a refusal so a shell-only test double stays a shell-only double;
     * the runner's daemon overrides it and advertises build.svn only when the client probe succeeded.
     */
    default BuildOutcome runSvn(SvnBuildJob job, Output output, BooleanSupplier cancelled) {
        throw new BuildFailedException("SVN_UNAVAILABLE", "this daemon has no system svn client");
    }

    /**
     * The revision {@code SvnInfoJob.repositoryUrl} currently resolves to. It opens no workspace and
     * runs no command: it is the cron poll's cheap read, so the control plane can compare it with the revision
     * the last successful run built instead of starting a checkout on every timer tick.
     *
     * @throws BuildFailedException with a platform reason code when the client cannot answer: no usable client,
     *     a refused credential, a forbidden path, an untrusted certificate or an unreachable repository
     */
    default String svnRevision(SvnInfoJob job) {
        throw new BuildFailedException("SVN_UNAVAILABLE", "this daemon has no system svn client");
    }
}
