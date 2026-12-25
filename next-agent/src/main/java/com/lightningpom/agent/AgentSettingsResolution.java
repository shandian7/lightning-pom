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

import static com.lightningpom.core.LaunchArgs.firstPresent;
import static com.lightningpom.core.LaunchArgs.parse;

import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.FileRoots;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** Resolution helpers extracted from {@link AgentSettings} to keep the settings record concise. */
final class AgentSettingsResolution {

    private AgentSettingsResolution() {}

    /**
     * The directories this agent will accept file writes into, materialised from the configured spec.
     */
    static FileRoots fileRoots(AgentSettings settings) {
        return FileRoots.parse(settings.fileRootSpec(), settings.maxFileBytes());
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
    static ExecutionPolicy executionPolicy(AgentSettings settings, Instant now) {
        ExecRoots roots = ExecRoots.parse(settings.execRootSpec());
        ExecutionEnvironment environment = ExecutionEnvironment.baseline();
        if (AgentSettings.EXEC_POLICY_ENFORCE.equals(settings.execPolicyMode())) {
            return enforcing(roots, environment);
        }
        requireShadowMode(settings);
        if (!roots.enabled()) {
            return ExecutionPolicy.shadowing(roots, environment, now.plus(Duration.ofDays(30)));
        }
        return ExecutionPolicy.shadowing(roots, environment, shadowDeadline(settings, now));
    }

    private static ExecutionPolicy enforcing(ExecRoots roots, ExecutionEnvironment environment) {
        if (!roots.enabled()) {
            throw new IllegalArgumentException(AgentSettings.EXEC_POLICY_OPTION + "="
                    + AgentSettings.EXEC_POLICY_ENFORCE
                    + " needs at least one " + AgentSettings.EXEC_ROOTS_OPTION
                    + " entry; otherwise every command with a"
                    + " working directory would be refused");
        }
        return ExecutionPolicy.enforcing(roots, environment);
    }

    private static void requireShadowMode(AgentSettings settings) {
        if (settings.execPolicyMode() != null
                && !settings.execPolicyMode().isBlank()
                && !AgentSettings.EXEC_POLICY_SHADOW.equals(settings.execPolicyMode())) {
            throw new IllegalArgumentException(AgentSettings.EXEC_POLICY_OPTION + " must be "
                    + AgentSettings.EXEC_POLICY_SHADOW + " or " + AgentSettings.EXEC_POLICY_ENFORCE + ", got "
                    + settings.execPolicyMode());
        }
    }

    private static Instant shadowDeadline(AgentSettings settings, Instant now) {
        if (settings.execPolicyShadowUntil() == null
                || settings.execPolicyShadowUntil().isBlank()) {
            throw new IllegalArgumentException(AgentSettings.EXEC_POLICY_SHADOW_UNTIL_OPTION + " is required when "
                    + AgentSettings.EXEC_ROOTS_OPTION + " is configured in shadow mode");
        }
        Instant deadline;
        try {
            deadline = LocalDate.parse(settings.execPolicyShadowUntil().trim())
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant();
        } catch (DateTimeParseException badDate) {
            throw new IllegalArgumentException(AgentSettings.EXEC_POLICY_SHADOW_UNTIL_OPTION
                    + " must be an ISO date (YYYY-MM-DD), got " + settings.execPolicyShadowUntil());
        }
        if (!now.isBefore(deadline)) {
            throw new IllegalArgumentException("the shadow period ended on " + settings.execPolicyShadowUntil()
                    + "; set " + AgentSettings.EXEC_POLICY_OPTION + "=" + AgentSettings.EXEC_POLICY_ENFORCE
                    + " to keep this agent running");
        }
        return deadline;
    }

    static AgentSettings from(String[] args, Map<String, String> env) {
        Map<String, String> options = parse(args);

        String server = firstPresent(options.get(AgentSettings.SERVER_OPTION), env.get("LIGHTNINGPOM_SERVER"));
        String name = firstPresent(options.get(AgentSettings.NAME_OPTION), env.get("LIGHTNINGPOM_AGENT_NAME"));
        String data = firstPresent(options.get(AgentSettings.DATA_OPTION), env.get("LIGHTNINGPOM_DATA"));
        String roots =
                firstPresent(options.get(AgentSettings.FILE_ROOTS_OPTION), env.get("LIGHTNINGPOM_AGENT_FILE_ROOTS"));
        String maxFileBytes = firstPresent(
                options.get(AgentSettings.MAX_FILE_BYTES_OPTION), env.get("LIGHTNINGPOM_AGENT_MAX_FILE_BYTES"));
        String serviceLogQuota = firstPresent(
                options.get(AgentSettings.SERVICE_LOG_QUOTA_OPTION), env.get("LIGHTNINGPOM_AGENT_SERVICE_LOG_QUOTA"));
        boolean insecure = options.containsKey(AgentSettings.ALLOW_INSECURE_OPTION);

        if (server == null) {
            throw new IllegalArgumentException(AgentSettings.SERVER_OPTION + " or LIGHTNINGPOM_SERVER is required");
        }

        long sizeLimit = maxFileBytes == null ? FileRoots.DEFAULT_MAX_FILE_BYTES : Long.parseLong(maxFileBytes);
        long logQuota = serviceLogQuota == null
                ? AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES
                : Long.parseLong(serviceLogQuota);

        String code = firstPresent(
                options.get(AgentSettings.ENROLLMENT_CODE_OPTION), env.get("LIGHTNINGPOM_AGENT_ENROLLMENT_CODE"));
        String upgradeKey = firstPresent(
                options.get(AgentSettings.UPGRADE_PUBLIC_KEY_OPTION), env.get("LIGHTNINGPOM_AGENT_UPGRADE_PUBLIC_KEY"));
        String manager = firstPresent(
                options.get(AgentSettings.SERVICE_MANAGER_OPTION), env.get("LIGHTNINGPOM_AGENT_SERVICE_MANAGER"));
        String managerPrefix = firstPresent(
                options.get(AgentSettings.SERVICE_MANAGER_PREFIX_OPTION),
                env.get("LIGHTNINGPOM_AGENT_SERVICE_MANAGER_PREFIX"));
        String execRoots =
                firstPresent(options.get(AgentSettings.EXEC_ROOTS_OPTION), env.get("LIGHTNINGPOM_AGENT_EXEC_ROOTS"));
        String execPolicy =
                firstPresent(options.get(AgentSettings.EXEC_POLICY_OPTION), env.get("LIGHTNINGPOM_AGENT_EXEC_POLICY"));
        String execShadowUntil = firstPresent(
                options.get(AgentSettings.EXEC_POLICY_SHADOW_UNTIL_OPTION),
                env.get("LIGHTNINGPOM_AGENT_EXEC_POLICY_SHADOW_UNTIL"));
        boolean allowDowngrade = options.containsKey(AgentSettings.ALLOW_DOWNGRADE_OPTION)
                || trueValue(env.get("LIGHTNINGPOM_AGENT_ALLOW_DOWNGRADE"));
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
                execPolicy == null || execPolicy.isBlank() ? AgentSettings.EXEC_POLICY_ENFORCE : execPolicy.trim(),
                execShadowUntil,
                allowDowngrade);
    }

    /** An environment variable carrying a switch is on only when it says so; an empty or absent one is off. */
    private static boolean trueValue(String value) {
        return value != null && ("true".equalsIgnoreCase(value.trim()) || "1".equals(value.trim()));
    }
}
