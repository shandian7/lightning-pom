package com.lightningpom.agent;

import static com.lightningpom.core.LaunchArgs.firstPresent;
import static com.lightningpom.core.LaunchArgs.isLoopback;
import static com.lightningpom.core.LaunchArgs.parse;

import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.upgrade.UpgradeHelper;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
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
public record AgentSettings(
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
     * The local trust anchor for self-upgrade (M15-10): a Base64 X.509 Ed25519 public key. The agent verifies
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
     * How the helper restarts this agent after swapping the release (M15-10): {@code systemd}, {@code winsw} or
     * {@code none} (bare start.sh/stop.sh). Explicit rather than sniffed, because a wrong guess would have the
     * helper call a service manager that is not there; the default is the bare shape every package can run.
     */
    public static final String SERVICE_MANAGER_OPTION = "--serviceManager";

    /**
     * The prefix the helper puts in front of the service manager's commands (M15-10).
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
        if (controlPlane == null) {
            throw new IllegalArgumentException("control plane URI is required");
        }
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("agent name is required");
        }
        if (dataDirectory == null) {
            throw new IllegalArgumentException("data directory is required");
        }
        if (attemptTimeout.isNegative() || attemptTimeout.isZero()) {
            throw new IllegalArgumentException("attempt timeout must be positive");
        }
        if (!unsecuredOverride && "ws".equals(controlPlane.getScheme()) && !isLoopback(controlPlane)) {
            throw new IllegalArgumentException("refusing unencrypted ws:// to a non-local host; "
                    + "use wss:// or pass " + ALLOW_INSECURE_OPTION + " deliberately");
        }
        if (!"ws".equals(controlPlane.getScheme()) && !"wss".equals(controlPlane.getScheme())) {
            throw new IllegalArgumentException(
                    "control plane URI must be ws:// or wss://, got " + controlPlane.getScheme());
        }
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("maxFileBytes must be positive");
        }
        if (serviceLogQuotaBytes <= 0) {
            throw new IllegalArgumentException("the service log quota must be positive");
        }
        // Parsed here rather than at first use, so a typo in a root is reported when the agent starts and
        // not when somebody is halfway through pushing a file.
        FileRoots.parse(fileRootSpec, maxFileBytes);
        if (serviceManager == null || serviceManager.isBlank()) {
            serviceManager = SERVICE_MANAGER_NONE;
        }
        if (!SERVICE_MANAGER_NONE.equals(serviceManager)
                && !SERVICE_MANAGER_SYSTEMD.equals(serviceManager)
                && !SERVICE_MANAGER_SYSTEMD_POLKIT.equals(serviceManager)
                && !SERVICE_MANAGER_WINSW.equals(serviceManager)) {
            throw new IllegalArgumentException(
                    SERVICE_MANAGER_OPTION + " must be none, systemd, systemd-polkit or winsw, got " + serviceManager);
        }
        // WinSW is a Windows service wrapper. Accepting it on a POSIX machine produced a helper that
        // called an executable that does not exist there, and the failure read as a broken upgrade rather
        // than as a configuration that cannot work on this platform.
        if (SERVICE_MANAGER_WINSW.equals(serviceManager) && !UpgradeHelper.isWindows()) {
            throw new IllegalArgumentException(SERVICE_MANAGER_OPTION + "=" + SERVICE_MANAGER_WINSW
                    + " is for Windows; this agent runs on " + System.getProperty("os.name", "this platform"));
        }
        serviceManagerPrefix = serviceManagerPrefix == null ? "" : serviceManagerPrefix.trim();
        upgradePublicKey = upgradePublicKey == null || upgradePublicKey.isBlank() ? null : upgradePublicKey.trim();
    }

    /**
     * The directories this agent will accept file writes into, materialised from the configured spec.
     */
    public FileRoots resolvedFileRoots() {
        return FileRoots.parse(fileRootSpec, maxFileBytes);
    }

    /**
     * The execution policy this machine runs under, materialised from the settings only the operator can set.
     *
     * <p>The mode and roots never come from the control plane: a policy a peer can loosen is not a policy.
     * Two combinations are refused at startup rather than discovered halfway through a command. Enforce without
     * any execution root would refuse every command that names a directory, so the agent would be useless for
     * reasons that read like a platform bug. Shadow <em>with</em> roots and no sunset date is the permanent
     * escape hatch the option exists to prevent; an agent that declares where commands may run must also say
     * when the observe-only period ends.
     *
     * <p>A machine with no execution roots still gets the environment baseline: a child never inherits the
     * agent's own deployment secrets. It simply has no path boundary to shadow, so the conventional short
     * sunset applies and nothing needs configuring.
     */
    public ExecutionPolicy resolvedExecutionPolicy(Instant now) {
        ExecRoots roots = ExecRoots.parse(execRootSpec);
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();
        boolean enforce = EXEC_POLICY_ENFORCE.equals(execPolicyMode);
        if (enforce && !roots.enabled()) {
            throw new IllegalArgumentException(EXEC_POLICY_OPTION + "=" + EXEC_POLICY_ENFORCE
                    + " needs at least one " + EXEC_ROOTS_OPTION + " entry; otherwise every command with a"
                    + " working directory would be refused");
        }
        if (enforce) {
            return ExecutionPolicy.enforcing(roots, environment);
        }
        if (execPolicyMode != null && !execPolicyMode.isBlank() && !EXEC_POLICY_SHADOW.equals(execPolicyMode)) {
            throw new IllegalArgumentException(EXEC_POLICY_OPTION + " must be " + EXEC_POLICY_SHADOW + " or "
                    + EXEC_POLICY_ENFORCE + ", got " + execPolicyMode);
        }
        if (!roots.enabled()) {
            return ExecutionPolicy.shadowing(roots, environment, now.plus(Duration.ofDays(30)));
        }
        if (execPolicyShadowUntil == null || execPolicyShadowUntil.isBlank()) {
            throw new IllegalArgumentException(EXEC_POLICY_SHADOW_UNTIL_OPTION + " is required when "
                    + EXEC_ROOTS_OPTION + " is configured in shadow mode");
        }
        Instant deadline;
        try {
            deadline = LocalDate.parse(execPolicyShadowUntil.trim())
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant();
        } catch (DateTimeParseException badDate) {
            throw new IllegalArgumentException(EXEC_POLICY_SHADOW_UNTIL_OPTION
                    + " must be an ISO date (YYYY-MM-DD), got " + execPolicyShadowUntil);
        }
        if (!now.isBefore(deadline)) {
            throw new IllegalArgumentException("the shadow period ended on " + execPolicyShadowUntil + "; set "
                    + EXEC_POLICY_OPTION + "=" + EXEC_POLICY_ENFORCE + " to keep this agent running");
        }
        return ExecutionPolicy.shadowing(roots, environment, deadline);
    }

    public static AgentSettings from(String[] args, Map<String, String> env) {
        Map<String, String> options = parse(args);

        String server = firstPresent(options.get(SERVER_OPTION), env.get("LIGHTNINGPOM_SERVER"));
        String name = firstPresent(options.get(NAME_OPTION), env.get("LIGHTNINGPOM_AGENT_NAME"));
        String data = firstPresent(options.get(DATA_OPTION), env.get("LIGHTNINGPOM_DATA"));
        String roots = firstPresent(options.get(FILE_ROOTS_OPTION), env.get("LIGHTNINGPOM_AGENT_FILE_ROOTS"));
        String maxFileBytes =
                firstPresent(options.get(MAX_FILE_BYTES_OPTION), env.get("LIGHTNINGPOM_AGENT_MAX_FILE_BYTES"));
        String serviceLogQuota =
                firstPresent(options.get(SERVICE_LOG_QUOTA_OPTION), env.get("LIGHTNINGPOM_AGENT_SERVICE_LOG_QUOTA"));
        boolean insecure = options.containsKey(ALLOW_INSECURE_OPTION);

        if (server == null) {
            throw new IllegalArgumentException(SERVER_OPTION + " or LIGHTNINGPOM_SERVER is required");
        }

        long sizeLimit = maxFileBytes == null ? FileRoots.DEFAULT_MAX_FILE_BYTES : Long.parseLong(maxFileBytes);
        long logQuota = serviceLogQuota == null ? DEFAULT_SERVICE_LOG_QUOTA_BYTES : Long.parseLong(serviceLogQuota);

        String code = firstPresent(options.get(ENROLLMENT_CODE_OPTION), env.get("LIGHTNINGPOM_AGENT_ENROLLMENT_CODE"));
        String upgradeKey =
                firstPresent(options.get(UPGRADE_PUBLIC_KEY_OPTION), env.get("LIGHTNINGPOM_AGENT_UPGRADE_PUBLIC_KEY"));
        String manager =
                firstPresent(options.get(SERVICE_MANAGER_OPTION), env.get("LIGHTNINGPOM_AGENT_SERVICE_MANAGER"));
        String managerPrefix = firstPresent(
                options.get(SERVICE_MANAGER_PREFIX_OPTION), env.get("LIGHTNINGPOM_AGENT_SERVICE_MANAGER_PREFIX"));
        String execRoots = firstPresent(options.get(EXEC_ROOTS_OPTION), env.get("LIGHTNINGPOM_AGENT_EXEC_ROOTS"));
        String execPolicy = firstPresent(options.get(EXEC_POLICY_OPTION), env.get("LIGHTNINGPOM_AGENT_EXEC_POLICY"));
        String execShadowUntil = firstPresent(
                options.get(EXEC_POLICY_SHADOW_UNTIL_OPTION), env.get("LIGHTNINGPOM_AGENT_EXEC_POLICY_SHADOW_UNTIL"));
        boolean allowDowngrade =
                options.containsKey(ALLOW_DOWNGRADE_OPTION) || trueValue(env.get("LIGHTNINGPOM_AGENT_ALLOW_DOWNGRADE"));
        return new AgentSettings(
                URI.create(server),
                name,
                Path.of(data == null ? "lightningpom-agent" : data),
                Duration.ofSeconds(15),
                insecure,
                roots == null ? "" : roots,
                sizeLimit,
                logQuota,
                code == null || code.isBlank() ? null : code.trim(),
                upgradeKey,
                manager,
                managerPrefix,
                execRoots == null ? "" : execRoots,
                execPolicy == null || execPolicy.isBlank() ? EXEC_POLICY_ENFORCE : execPolicy.trim(),
                execShadowUntil,
                allowDowngrade);
    }

    /** An environment variable carrying a switch is on only when it says so; an empty or absent one is off. */
    private static boolean trueValue(String value) {
        return value != null && ("true".equalsIgnoreCase(value.trim()) || "1".equals(value.trim()));
    }
}
