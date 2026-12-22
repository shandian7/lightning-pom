package com.lightningpom.core.process;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** TERM, a bounded grace period, then KILL for one child and its descendants. */
public final class ProcessTermination {

    private static final Duration KILL_GRACE = Duration.ofSeconds(2);

    private ProcessTermination() {}

    /**
     * Stops only the supplied process tree. No process-group id is guessed, so an unrelated group cannot be
     * signalled by a recycled or mistaken pgid.
     *
     * @return true only after the child and every observed descendant are no longer alive
     */
    public static boolean terminate(Process process, Duration grace) {
        List<ProcessHandle> observed =
                new ArrayList<>(process.toHandle().descendants().toList());
        observed.add(process.toHandle());
        for (ProcessHandle handle : observed) {
            handle.destroy();
        }
        if (awaitExit(observed, grace)) {
            return true;
        }

        observed.addAll(process.toHandle().descendants().toList());
        for (ProcessHandle handle : observed) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        if (!awaitExit(observed, KILL_GRACE)) {
            return false;
        }
        List<ProcessHandle> late = process.toHandle().descendants().toList();
        for (ProcessHandle handle : late) {
            handle.destroyForcibly();
        }
        return awaitExit(late, KILL_GRACE);
    }

    private static boolean awaitExit(List<ProcessHandle> handles, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        boolean interrupted = false;
        try {
            do {
                if (handles.stream().noneMatch(ProcessHandle::isAlive)) {
                    return true;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
            } while (true);
        } catch (InterruptedException e) {
            interrupted = true;
            return handles.stream().noneMatch(ProcessHandle::isAlive);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
