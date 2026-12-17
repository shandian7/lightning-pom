package com.lightningpom.runner;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.core.process.ProcessTermination;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * The process plumbing every build step shares: streaming a child's output, noticing a cancel, quoting a path
 * for the shell, and sweeping a child's whole tree and pipes when it has to die.
 *
 * <p>Static and stateless on purpose. A step that owns a child needs these answers and none of the daemon's
 * configuration, so the steps and the daemon read one implementation rather than each keeping a copy.
 */
final class BuildProcesses {

    private BuildProcesses() {}

    /**
     * Lets the reader take what the exited process already wrote before the pipes are closed. Without this a
     * failure's own message - the only place the client's error code lives - could be cut off mid-line.
     */
    static void awaitDrain(Thread drain) {
        try {
            drain.join(2_000);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
        drain.interrupt();
    }

    static Thread pump(InputStream stream, BuildLogStream tag, Output output) {
        return Thread.ofVirtual().name("build-output-" + tag).start(() -> {
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                char[] buffer = new char[8_192];
                int read;
                while ((read = reader.read(buffer)) >= 0) {
                    if (read > 0) {
                        output.line(tag, new String(buffer, 0, read));
                    }
                }
            } catch (IOException bestEffortFailure) {
                // A killed process closes its pipes mid-read; whatever was streamed stays valid.

                System.getLogger(BuildProcesses.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
    }

    static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new BuildFailedException("CANCELLED", "the control plane cancelled the build");
        }
    }

    /** One POSIX shell word for a path the platform chose: single-quoted, with embedded quotes escaped. */
    static String shellQuote(Path path) {
        return "'" + path.toString().replace("'", "'\\''") + "'";
    }

    /** TERM, grace, then KILL; the result is safe to use as a cancellation acknowledgement. */
    static boolean killTree(Process process) {
        return ProcessTermination.terminate(process, Duration.ofSeconds(2));
    }

    static BuildFailedException cancelled(Process process, String message) {
        return new BuildFailedException("CANCELLED", message, null, null, killTree(process));
    }

    static BuildFailedException timedOut(Process process, String message) {
        return new BuildFailedException("TIMED_OUT", message, null, null, killTree(process));
    }

    static void closePipes(Process process) {
        try {
            process.getInputStream().close();
        } catch (IOException bestEffortFailure) {
            // already closed by the kill

            System.getLogger(BuildProcesses.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        try {
            process.getErrorStream().close();
        } catch (IOException bestEffortFailure) {
            // same

            System.getLogger(BuildProcesses.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        try {
            process.getOutputStream().close();
        } catch (IOException bestEffortFailure) {
            // same

            System.getLogger(BuildProcesses.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
