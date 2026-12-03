package com.lightningpom.agent.exec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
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
 * <p>Shadow carries a deadline. Without one it becomes a permanent escape hatch: the day the deployment forgets
 * about it, the machine is running in the mode that never refuses anything, and nobody notices because nothing
 * fails.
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
    private final Instant shadowDeadline;

    private ExecutionPolicy(ExecRoots roots, ExecutionEnvironment environment, Mode mode, Instant shadowDeadline) {
        this.roots = Objects.requireNonNull(roots, "roots");
        this.environment = Objects.requireNonNull(environment, "environment");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.shadowDeadline = shadowDeadline;
    }

    public static ExecutionPolicy enforcing(ExecRoots roots, ExecutionEnvironment environment) {
        return new ExecutionPolicy(roots, environment, Mode.ENFORCE, null);
    }

    /**
     * @param deadline the day the shadow mode stops being accepted; required, because an endless shadow is
     *     the thing this mode is for
     */
    public static ExecutionPolicy shadowing(ExecRoots roots, ExecutionEnvironment environment, Instant deadline) {
        if (deadline == null) {
            throw new IllegalArgumentException("a shadow policy needs a deadline");
        }
        return new ExecutionPolicy(roots, environment, Mode.SHADOW, deadline);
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
        return decide(absolutePath, null, null, overlay, java.util.List.of(), null);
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
            java.util.List<String> pathPrepend,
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
        Path candidate;
        try {
            candidate = Path.of(absolutePath);
        } catch (InvalidPathException notAPath) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE", "workingDirectory", "the working directory is not a path this machine can use");
        }
        if (!candidate.isAbsolute()) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory must be absolute, got " + absolutePath);
        }
        Path root = rootContaining(candidate);
        if (root == null) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is not inside a directory this machine allows");
        }
        Path normalized = candidate.normalize();
        if (!normalized.startsWith(root)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is not inside a directory this machine allows");
        }
        if (containsSymbolicLink(root, normalized)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_SYMLINK",
                    "workingDirectory",
                    "the working directory " + absolutePath + " passes through a symbolic link");
        }
        Path real;
        Path expected;
        try {
            real = normalized.toRealPath();
            // The root is compared in its own real form, because the operator may have declared it through a
            // link - on macOS /var is /private/var - and the segments inside it are the ones already checked
            // for links above. What this catches is a final component that is an alias for somewhere else.
            expected = root.toRealPath().resolve(root.relativize(normalized)).normalize();
        } catch (IOException unreadable) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR",
                    "workingDirectory",
                    "the working directory " + absolutePath + " does not exist on this machine");
        }
        if (!real.equals(expected)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory " + absolutePath
                            + " resolves to a different directory than the one checked");
        }
        if (!Files.isDirectory(real)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is not a directory");
        }
        if (Files.isWritable(real) && Files.isReadable(real) && worldWritable(real)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_WORLD_WRITABLE",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is writable by other users on this machine");
        }
        return real;
    }

    /**
     * The directory a command runs in when the request names a root and a path inside it, which is the shape
     * the newer frame carries: an id this machine declared and a relative path inside it.
     */
    public Path resolveRooted(String rootId, String relativePath) {
        Path root;
        try {
            root = roots.root(rootId);
        } catch (IllegalArgumentException unknownRoot) {
            throw new CommandRefusedException(
                    "EXEC_ROOT_UNKNOWN",
                    "rootId",
                    "the command asked for the execution root '" + rootId + "', which this machine does not have");
        }
        Path normalizedRoot = root.normalize();
        Path candidate;
        try {
            candidate = normalizedRoot
                    .resolve(relativePath == null ? "." : relativePath)
                    .normalize();
        } catch (InvalidPathException notAPath) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE", "relativePath", "the working directory is not a path this machine can use");
        }
        if (!candidate.startsWith(normalizedRoot)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "relativePath",
                    "the working directory climbs out of the execution root '" + rootId + "'");
        }
        if (containsSymbolicLink(normalizedRoot, candidate)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_SYMLINK", "relativePath", "the working directory passes through a symbolic link");
        }
        Path real;
        Path expected;
        try {
            real = candidate.toRealPath();
            // The root itself may have been declared through a link - on macOS a temp directory under /var
            // resolves under /private/var. Comparing the candidate's raw form would refuse every such root,
            // so the expected path is the root's own real form with the checked relative segments appended.
            // What this still catches is a final component that is an alias for somewhere else.
            expected = root.toRealPath().resolve(root.relativize(candidate)).normalize();
        } catch (IOException unreadable) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR", "relativePath", "the working directory does not exist on this machine");
        }
        if (!real.equals(expected)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "relativePath",
                    "the working directory resolves to a different directory than the one checked");
        }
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
        Path actual = workingDirectoryOf(process);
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

    /**
     * Where a running child actually is, on the platforms that say. Linux exposes it as a symbolic link
     * under {@code /proc}; nothing else is available through the JDK, so the answer is null there and the
     * caller treats the check as unavailable rather than as passed.
     */
    private static Path workingDirectoryOf(Process process) {
        try {
            Path link = Path.of("/proc", Long.toString(process.pid()), "cwd");
            if (!Files.isReadable(link)) {
                return null;
            }
            return Files.readSymbolicLink(link);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** The root a path sits inside, or null when it sits inside none of them. */
    private Path rootContaining(Path candidate) {
        Path best = null;
        for (Path root : roots.roots().values()) {
            Path normalized = root.normalize();
            if (!candidate.startsWith(normalized)) {
                continue;
            }
            if (best == null || normalized.getNameCount() > best.getNameCount()) {
                best = normalized;
            }
        }
        return best;
    }

    /** Whether any segment between the root and the path is a symbolic link. */
    private static boolean containsSymbolicLink(Path root, Path candidate) {
        Path current = root;
        for (Path segment : root.relativize(candidate)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                return true;
            }
        }
        return false;
    }

    private static boolean worldWritable(Path directory) {
        try {
            Object permissions = Files.getAttribute(directory, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            if (permissions instanceof Integer mode) {
                return (mode & 022) != 0;
            }
        } catch (IOException | UnsupportedOperationException | SecurityException notPosix) {
            // A filesystem without POSIX permissions cannot be judged by them; the containment and symlink
            // checks above still apply, and refusing everything would be worse than not judging this one.
            return false;
        }
        return false;
    }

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

        /** The legacy shape, for a dispatch that named an absolute path and carried no policy id. */
        public Decision(
                Path directory,
                Map<String, String> environment,
                List<String> droppedEnvironment,
                String refusalCode,
                String refusalField,
                String refusalReason) {
            this(
                    directory,
                    environment,
                    droppedEnvironment,
                    refusalCode,
                    refusalField,
                    refusalReason,
                    null,
                    null,
                    null);
        }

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
