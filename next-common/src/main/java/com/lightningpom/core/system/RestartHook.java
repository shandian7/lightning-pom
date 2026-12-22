package com.lightningpom.core.system;

/**
 * How the executor asks the installation to restart itself (upgrade centre P2).
 *
 * <p>The executor deliberately does not know whether this deployment runs under systemd, WinSW or a bare
 * {@code start.sh}: those are deployment facts, and guessing one would make the executor wrong everywhere
 * else. It asks through this port and the deployment supplies the answer.
 */
public interface RestartHook {

    /**
     * Restarts the control plane.
     *
     * @return whether the restart was actually requested - a hook that only records must say so, because the
     *     executor reports "restarted" only when something will really come back up
     */
    boolean restart(String reason);
}
