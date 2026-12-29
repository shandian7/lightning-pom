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
package com.lightningpom.agent.exec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What this machine is willing to run, and where.
 *
 * <p>The decision lives here and nowhere else, because a check that callers may forget is not a boundary. The
 * control plane can be wrong and the control plane can be broken; neither changes what this agent will execute,
 * because the roots, the forbidden names and the mode are all read from this machine's own configuration.
 *
 * <p>Two modes, and the difference between them is the whole rollout. {@link Mode#SHADOW} decides and does not
 * block: it records what enforcing would have refused and runs the command anyway, so a deployment can see the
 * real distribution before it breaks anything. {@link Mode#ENFORCE} decides and blocks. The environment is
 * narrowed in both, because the leak it closes - a child inheriting the agent's own secrets - is not a
 * behaviour anybody depends on, and closing it early is free.
 *
 * <p>Shadow carries a deadline enforced by the caller: without one it becomes a permanent escape hatch, so
 * {@link #shadowing} requires a non-null deadline and the settings resolver rejects an expired one.
 */
public final class ExecutionPolicy {

    /** How the policy answers. */
    public enum Mode {
        SHADOW,
        ENFORCE
    }

    private final ExecRoots roots;
    private final ExecutionEnvironment environment;
    private final Mode mode;

    private ExecutionPolicy(ExecRoots roots, ExecutionEnvironment environment, Mode mode) {
        this.roots = Objects.requireNonNull(roots, "roots");
        this.environment = Objects.requireNonNull(environment, "environment");
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    public static ExecutionPolicy enforcing(ExecRoots roots, ExecutionEnvironment environment) {
        return new ExecutionPolicy(roots, environment, Mode.ENFORCE);
    }

    /**
     * @param deadline the day the shadow mode stops being accepted; required, because an endless shadow is
     *     the thing this mode is for
     */
    public static ExecutionPolicy shadowing(ExecRoots roots, ExecutionEnvironment environment, Instant deadline) {
        if (deadline == null) {
            throw new IllegalArgumentException("a shadow policy needs a deadline");
        }
        return new ExecutionPolicy(roots, environment, Mode.SHADOW);
    }

    public Mode mode() {
        return mode;
    }

    public boolean enforcing() {
        return mode == Mode.ENFORCE;
    }

    public ExecRoots roots() {
        return roots;
    }

    public ExecutionEnvironment environment() {
        return environment;
    }

    /**
     * What a command would run with, and what the policy would have refused.
     *
     * @throws CommandRefusedException in enforce mode, when the request is not allowed
     */
    public Decision decide(String absolutePath, Map<String, String> overlay) {
        return decide(absolutePath, null, null, overlay, List.of(), null);
    }

    /**
     * The V2 decision: the directory comes from a root id the operator declared and a relative path inside it,
     * and the requested {@code pathPrepend} is checked alongside the environment before anything is spawned.
     *
     * <p>The root id is resolved even in shadow mode, because the point of a shadow is to learn what enforcing
     * would refuse; a refusal recorded here is that fact. Shadow still runs the command with the original
     * environment shape when the path is refused, the same as the legacy path, so an early shadow cannot break
     * a pipeline that has not moved its directories yet.
     */
    public Decision decide(
            String absolutePath,
            String rootId,
            String relativePath,
            Map<String, String> overlay,
            List<String> pathPrepend,
            String policyId) {
        ExecutionEnvironment.Result environment = this.environment.apply(overlay, pathPrepend, enforcing());
        String refusalCode = null;
        String refusalField = null;
        String refusalReason = null;
        Path directory = null;
        boolean rooted = rootId != null && !rootId.isBlank();
        try {
            if (rooted) {
                directory = resolveRooted(rootId, relativePath);
            } else if (absolutePath != null && !absolutePath.isBlank()) {
                directory = resolveWorkingDirectory(absolutePath);
            }
        } catch (CommandRefusedException refused) {
            if (enforcing()) {
                throw refused;
            }
            // Shadow runs the command the way it used to run, and says what it would have refused.
            refusalCode = refused.code();
            refusalField = refused.field();
            refusalReason = refused.getMessage();
            directory = rooted ? null : Path.of(absolutePath);
        }
        return new Decision(
                directory,
                environment.environment(),
                environment.dropped(),
                refusalCode,
                refusalField,
                refusalReason,
                rooted ? rootId : null,
                rooted ? relativePath : null,
                policyId == null || policyId.isBlank() ? null : policyId);
    }

    /**
     * The directory a command runs in, checked against this machine's execution roots.
     *
     * <p>The path an older frame carries is absolute, which means the peer chose it. It is allowed only when it
     * lands inside a root this machine declared, and it is checked the way a file path is checked and then some:
     * no segment of it may be a symbolic link, because executing through a link runs the link's target and the
     * target can be swapped between the check and the use, and the real path must be the path that was checked.
     */
    public Path resolveWorkingDirectory(String absolutePath) {
        if (absolutePath == null || absolutePath.isBlank()) {
            return null;
        }
        Path candidate = ExecutionPathChecks.parseAbsolutePath(absolutePath);
        Path normalized = candidate.normalize();
        Path root = ExecutionPathChecks.requireAllowedRoot(roots, absolutePath, candidate, normalized);
        ExecutionPathChecks.requireNoSymbolicLink(absolutePath, root, normalized);
        Path real = ExecutionPathChecks.resolveCheckedRealPath(absolutePath, root, normalized);
        ExecutionPathChecks.requireDirectory(absolutePath, real);
        ExecutionPathChecks.requireNotWorldWritable(absolutePath, real);
        return real;
    }

    /**
     * The directory a command runs in when the request names a root and a path inside it, which is the shape
     * the newer frame carries: an id this machine declared and a relative path inside it.
     */
    public Path resolveRooted(String rootId, String relativePath) {
        Path root = ExecutionPathChecks.requireRoot(rootId, roots);
        Path normalizedRoot = root.normalize();
        Path candidate = ExecutionPathChecks.resolveRootedCandidate(normalizedRoot, relativePath);
        ExecutionPathChecks.requireRootedContainment(rootId, normalizedRoot, candidate);
        Path real = ExecutionPathChecks.resolveRootedRealPath(root, candidate);
        if (!Files.isDirectory(real)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR", "relativePath", "the working directory is not a directory");
        }
        return real;
    }

    /**
     * The check after the child started: the directory it is actually in, which is what the process will use
     * for every relative path it touches.
     *
     * <p>This is a detection and not a prevention, and it has to be labelled as one. Between the check above
     * and the child running, the directory can be replaced; reading the child's own working directory back
     * catches that after the fact and kills the child, but the window exists and a reader should not be told
     * otherwise.
     */
    public void verifyStarted(Process process, Path expected) {
        if (expected == null || process == null) {
            return;
        }
        Path actual = ExecutionPathChecks.workingDirectoryOf(process);
        if (actual == null) {
            // This platform does not expose a child's working directory, so the check has nothing to read.
            // The containment and symlink rules above still applied; what is missing here is the detection
            // of a directory that was swapped between the check and the start, and that gap is stated
            // rather than papered over.
            return;
        }
        try {
            if (!actual.toRealPath().equals(expected.toRealPath())) {
                throw new CommandRefusedException(
                        "EXEC_PATH_CHANGED",
                        "workingDirectory",
                        "the command's working directory changed between the check and the start");
            }
        } catch (IOException e) {
            throw new CommandRefusedException(
                    "EXEC_PATH_CHANGED",
                    "workingDirectory",
                    "the command's working directory could not be read back after the start");
        }
    }

    /** The root a path sits inside, or null when it sits inside none of them. */

    /**
     * What a command would run with: the directory, the environment, and the refusal the policy recorded.
     *
     * @param refusalCode null when the policy allowed the request
     */
    public record Decision(
            Path directory,
            Map<String, String> environment,
            List<String> droppedEnvironment,
            String refusalCode,
            String refusalField,
            String refusalReason,
            String cwdRootId,
            String cwdRelative,
            String policyId) {

        public Decision {
            environment = Map.copyOf(environment);
            droppedEnvironment = List.copyOf(droppedEnvironment);
        }

        /** Whether the policy would have refused this request. */
        public boolean wouldRefuse() {
            return refusalCode != null;
        }
    }
}
