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
package com.lightningpom.agent;

import static com.lightningpom.core.LaunchArgs.isLoopback;

import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.upgrade.UpgradeHelper;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * What an operator has to tell the agent: where the control plane is, who this machine is, and where
 * to keep its identity.
 *
 * <p>Plain <code>ws://</code> is accepted only for a loopback host. The agent carries an Ed25519
 * private key and executes commands, so sending that over an unencrypted link to a remote host would
 * make the credential and the command stream visible on the wire; an explicit override exists for
 * lab use and says so in the option name.
 *
 * <p>{@code enrollmentCode} may be null: a machine that is already enrolled does not need it again, and one
 * that is not will be refused at its first handshake until an operator gives it a code.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record AgentSettings(AgentConnection connection, AgentFiles files, AgentService service, AgentUpgrade upgrade) {

    /** Half a gibibyte is fifty services at their own ten-mebibyte-by-five budgets. */
    public static final long DEFAULT_SERVICE_LOG_QUOTA_BYTES = 512L * 1024 * 1024;

    public static final String SERVER_OPTION = "--server";
    public static final String NAME_OPTION = "--name";
    public static final String DATA_OPTION = "--data";
    public static final String ALLOW_INSECURE_OPTION = "--allow-insecure-ws";

    /**
     * The one-time code that turns this machine's public key into an agent row. Optional, because a machine
     * that is already enrolled never needs it again: {@code AgentEnrollment} records the success in the data
     * directory, and a second attempt with a spent code is refused by the control plane anyway.
     */
    public static final String ENROLLMENT_CODE_OPTION = "--code";

    public static final String FILE_ROOTS_OPTION = "--fileRoots";

    /**
     * The directories a command may run in, named by the operator on this machine.
     *
     * <p>Separate from the file roots because the two answer different questions: a file root says where the
     * agent may read and write, an execution root says where it may <em>be</em> while it runs something. An
     * execution root also has to belong to the agent's own user and not be writable by anyone else, which a
     * file root does not.
     */
    public static final String EXEC_ROOTS_OPTION = "--execRoots";

    /**
     * Which mode the execution policy runs in: {@code shadow} decides and does not block, {@code enforce}
     * decides and blocks.
     *
     * <p>It is this machine's own setting and never the control plane's, because a policy a peer can loosen
     * is not a policy. The default is {@code enforce}: on a first deployment there is no installed base to
     * protect from a surprise refusal, and a machine that has not been told where work may happen refuses to
     * start rather than running everything - which is the honest answer to an operator who has not said
     * yet. Shadow exists for the host that needs to watch what would be refused before it starts refusing,
     * and it must name a sunset date.
     */
    public static final String EXEC_POLICY_OPTION = "--execPolicy";

    /**
     * The day the shadow mode stops being accepted.
     *
     * <p>A shadow without an end date is a permanent escape hatch: the day the deployment forgets about it,
     * the machine runs in the mode that never refuses anything, and nobody notices because nothing fails.
     */
    public static final String EXEC_POLICY_SHADOW_UNTIL_OPTION = "--execPolicyShadowUntil";

    /** The mode names the option accepts. */
    public static final String EXEC_POLICY_SHADOW = "shadow";

    public static final String EXEC_POLICY_ENFORCE = "enforce";
    public static final String MAX_FILE_BYTES_OPTION = "--maxFileBytes";
    public static final String SERVICE_LOG_QUOTA_OPTION = "--serviceLogQuota";

    /**
     * The local trust anchor for self-upgrade: a Base64 X.509 Ed25519 public key. The agent verifies
     * every offered package against THIS key, never against one the control plane sends — a compromised control
     * plane must not be able to replace the machine by supplying its own key. Optional: without it the agent
     * simply does not advertise {@code agent.upgrade}.
     */
    public static final String UPGRADE_PUBLIC_KEY_OPTION = "--upgradePublicKey";

    /**
     * Whether this machine accepts an upgrade package older than the version it runs. Off by default: the
     * platform already refuses a package that is not newer, but the platform is not the boundary - a
     * compromised control plane could offer an older release that carries a known hole, and the machine that
     * was fixed would be the one that goes back. Only an operator standing at the machine turns this on.
     */
    public static final String ALLOW_DOWNGRADE_OPTION = "--allow-downgrade";

    /**
     * How the helper restarts this agent after swapping the release: {@code systemd}, {@code winsw} or
     * {@code none} (bare start.sh/stop.sh). Explicit rather than sniffed, because a wrong guess would have the
     * helper call a service manager that is not there; the default is the bare shape every package can run.
     */
    public static final String SERVICE_MANAGER_OPTION = "--serviceManager";

    /**
     * The prefix the helper puts in front of the service manager's commands.
     *
     * <p>A systemd unit is a system service, so stopping it needs privilege the agent's own account does
     * not have - the runbook grants it through a sudoers rule limited to the exact systemctl commands. That
     * rule only bites when the command is prefixed with sudo, so the prefix is configuration rather than a
     * guess: {@code sudo} for the runbook's shape, empty for a user-level unit or a machine where the agent
     * already runs as root.
     */
    public static final String SERVICE_MANAGER_PREFIX_OPTION = "--serviceManagerPrefix";

    public static final String SERVICE_MANAGER_NONE = "none";
    public static final String SERVICE_MANAGER_SYSTEMD = "systemd";

    /**
     * systemd without sudo: the helper asks PID 1 over D-Bus and a polkit rule answers. This is the only
     * restart path that works with {@code NoNewPrivileges=yes}, because it never execs a setuid binary.
     */
    public static final String SERVICE_MANAGER_SYSTEMD_POLKIT = "systemd-polkit";

    public static final String SERVICE_MANAGER_WINSW = "winsw";

    public AgentSettings {
        java.util.Objects.requireNonNull(connection, "connection");
        java.util.Objects.requireNonNull(files, "files");
        java.util.Objects.requireNonNull(service, "service");
        java.util.Objects.requireNonNull(upgrade, "upgrade");
        if (connection.controlPlane() == null) {
            throw new IllegalArgumentException("control plane URI is required");
        }
        if (connection.agentName() == null || connection.agentName().isBlank()) {
            throw new IllegalArgumentException("agent name is required");
        }
        if (connection.dataDirectory() == null) {
            throw new IllegalArgumentException("data directory is required");
        }
        if (connection.attemptTimeout().isNegative()
                || connection.attemptTimeout().isZero()) {
            throw new IllegalArgumentException("attempt timeout must be positive");
        }
        if (!connection.unsecuredOverride()
                && "ws".equals(connection.controlPlane().getScheme())
                && !isLoopback(connection.controlPlane())) {
            throw new IllegalArgumentException("refusing unencrypted ws:// to a non-local host; "
                    + "use wss:// or pass " + ALLOW_INSECURE_OPTION + " deliberately");
        }
        if (!"ws".equals(connection.controlPlane().getScheme())
                && !"wss".equals(connection.controlPlane().getScheme())) {
            throw new IllegalArgumentException("control plane URI must be ws:// or wss://, got "
                    + connection.controlPlane().getScheme());
        }
        if (files.maxFileBytes() <= 0) {
            throw new IllegalArgumentException("maxFileBytes must be positive");
        }
        if (service.serviceLogQuotaBytes() <= 0) {
            throw new IllegalArgumentException("the service log quota must be positive");
        }
        // Parsed here rather than at first use, so a typo in a root is reported when the agent starts and
        // not when somebody is halfway through pushing a file.
        FileRoots.parse(files.fileRootSpec(), files.maxFileBytes());
        String manager = service.serviceManager();
        if (manager == null || manager.isBlank()) {
            manager = SERVICE_MANAGER_NONE;
        }
        if (!SERVICE_MANAGER_NONE.equals(manager)
                && !SERVICE_MANAGER_SYSTEMD.equals(manager)
                && !SERVICE_MANAGER_SYSTEMD_POLKIT.equals(manager)
                && !SERVICE_MANAGER_WINSW.equals(manager)) {
            throw new IllegalArgumentException(
                    SERVICE_MANAGER_OPTION + " must be none, systemd, systemd-polkit or winsw, got " + manager);
        }
        // WinSW is a Windows service wrapper. Accepting it on a POSIX machine produced a helper that
        // called an executable that does not exist there, and the failure read as a broken upgrade rather
        // than as a configuration that cannot work on this platform.
        if (SERVICE_MANAGER_WINSW.equals(manager) && !UpgradeHelper.isWindows()) {
            throw new IllegalArgumentException(SERVICE_MANAGER_OPTION + "=" + SERVICE_MANAGER_WINSW
                    + " is for Windows; this agent runs on " + System.getProperty("os.name", "this platform"));
        }
        service = new AgentService(
                manager,
                service.serviceManagerPrefix() == null
                        ? ""
                        : service.serviceManagerPrefix().trim(),
                service.serviceLogQuotaBytes());
        upgrade = new AgentUpgrade(
                upgrade.upgradePublicKey() == null || upgrade.upgradePublicKey().isBlank()
                        ? null
                        : upgrade.upgradePublicKey().trim(),
                upgrade.allowDowngrade());
    }

    /** Materialised file roots for this agent (see {@link AgentSettingsResolution}). */
    public FileRoots resolvedFileRoots() {
        return AgentSettingsResolution.fileRoots(this);
    }

    /** The execution policy this machine runs under (see {@link AgentSettingsResolution}). */
    public ExecutionPolicy resolvedExecutionPolicy(Instant now) {
        return AgentSettingsResolution.executionPolicy(this, now);
    }

    public static AgentSettings from(String[] args, Map<String, String> env) {
        return AgentSettingsResolution.from(args, env);
    }

    public AgentSettings(
            URI controlPlane,
            String agentName,
            Path dataDirectory,
            Duration attemptTimeout,
            boolean unsecuredOverride,
            String fileRootSpec,
            long maxFileBytes,
            long serviceLogQuotaBytes,
            String enrollmentCode,
            String upgradePublicKey,
            String serviceManager,
            String serviceManagerPrefix,
            String execRootSpec,
            String execPolicyMode,
            String execPolicyShadowUntil,
            boolean allowDowngrade) {
        this(
                new AgentConnection(
                        controlPlane, agentName, dataDirectory, attemptTimeout, unsecuredOverride, enrollmentCode),
                new AgentFiles(fileRootSpec, maxFileBytes, execRootSpec, execPolicyMode, execPolicyShadowUntil),
                new AgentService(serviceManager, serviceManagerPrefix, serviceLogQuotaBytes),
                new AgentUpgrade(upgradePublicKey, allowDowngrade));
    }

    public URI controlPlane() {
        return connection.controlPlane();
    }

    public String agentName() {
        return connection.agentName();
    }

    public Path dataDirectory() {
        return connection.dataDirectory();
    }

    public Duration attemptTimeout() {
        return connection.attemptTimeout();
    }

    public boolean unsecuredOverride() {
        return connection.unsecuredOverride();
    }

    public String enrollmentCode() {
        return connection.enrollmentCode();
    }

    public String fileRootSpec() {
        return files.fileRootSpec();
    }

    public long maxFileBytes() {
        return files.maxFileBytes();
    }

    public String execRootSpec() {
        return files.execRootSpec();
    }

    public String execPolicyMode() {
        return files.execPolicyMode();
    }

    public String execPolicyShadowUntil() {
        return files.execPolicyShadowUntil();
    }

    public String serviceManager() {
        return service.serviceManager();
    }

    public String serviceManagerPrefix() {
        return service.serviceManagerPrefix();
    }

    public long serviceLogQuotaBytes() {
        return service.serviceLogQuotaBytes();
    }

    public String upgradePublicKey() {
        return upgrade.upgradePublicKey();
    }

    public boolean allowDowngrade() {
        return upgrade.allowDowngrade();
    }
}
