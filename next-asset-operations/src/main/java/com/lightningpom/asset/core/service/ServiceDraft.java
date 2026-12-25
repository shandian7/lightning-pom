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
package com.lightningpom.asset.core.service;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The plaintext shape a service write carries. It is validated by building the wire payload it will
 * become, so the frame's bounds and mode-specific rules are the single source of truth rather than a second
 * copy here. The environment is plaintext only inside this draft; the use case seals it before anything is
 * stored, and the payload carries the opened values to the agent alone.
 *
 * <p>The 15 flat components are grouped into identity, launch and settings; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record ServiceDraft(ServiceDraftIdentity identity, ServiceDraftLaunch launch, ServiceDraftSettings settings) {

    public ServiceDraft {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(launch, "launch");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(identity.agentId(), "agentId");
        Objects.requireNonNull(identity.runMode(), "runMode");
        Objects.requireNonNull(settings.restartPolicy(), "restartPolicy");
        identity =
                new ServiceDraftIdentity(identity.agentId(), ServiceNames.require(identity.name()), identity.runMode());
        settings = new ServiceDraftSettings(
                settings.environment() == null ? Map.of() : Map.copyOf(settings.environment()),
                settings.restartPolicy(),
                settings.autoStart(),
                settings.logMaxBytes(),
                settings.logKeepFiles(),
                settings.probe() == null ? ServiceProbe.none() : settings.probe());
    }

    public ServiceDraft(
            UUID agentId,
            String name,
            ServiceRunMode runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            Map<String, String> environment,
            ServiceRestartPolicy restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            ServiceProbe probe) {
        this(
                new ServiceDraftIdentity(agentId, name, runMode),
                new ServiceDraftLaunch(mainClass, jvmArgs, args, command, scriptId, workingDirectory),
                new ServiceDraftSettings(environment, restartPolicy, autoStart, logMaxBytes, logKeepFiles, probe));
    }

    /** A draft that names no probe. */
    public ServiceDraft(
            UUID agentId,
            String name,
            ServiceRunMode runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            Map<String, String> environment,
            ServiceRestartPolicy restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles) {
        this(
                agentId,
                name,
                runMode,
                mainClass,
                jvmArgs,
                args,
                command,
                scriptId,
                workingDirectory,
                environment,
                restartPolicy,
                autoStart,
                logMaxBytes,
                logKeepFiles,
                ServiceProbe.none());
    }

    public UUID agentId() {
        return identity.agentId();
    }

    public String name() {
        return identity.name();
    }

    public ServiceRunMode runMode() {
        return identity.runMode();
    }

    public String mainClass() {
        return launch.mainClass();
    }

    public String jvmArgs() {
        return launch.jvmArgs();
    }

    public String args() {
        return launch.args();
    }

    public String command() {
        return launch.command();
    }

    public UUID scriptId() {
        return launch.scriptId();
    }

    public String workingDirectory() {
        return launch.workingDirectory();
    }

    public Map<String, String> environment() {
        return settings.environment();
    }

    public ServiceRestartPolicy restartPolicy() {
        return settings.restartPolicy();
    }

    public boolean autoStart() {
        return settings.autoStart();
    }

    public long logMaxBytes() {
        return settings.logMaxBytes();
    }

    public int logKeepFiles() {
        return settings.logKeepFiles();
    }

    public ServiceProbe probe() {
        return settings.probe();
    }

    /** The validated wire payload for one identity/version; also what the gateway delivers to the agent. */
    public ServiceDefinitionPayload payload(String serviceId, long version) {
        return new ServiceDefinitionPayload(
                serviceId,
                agentId().toString(),
                name(),
                runMode(),
                mainClass(),
                jvmArgs(),
                args(),
                command(),
                scriptId() == null ? null : scriptId().toString(),
                workingDirectory(),
                environment(),
                restartPolicy(),
                autoStart(),
                logMaxBytes(),
                logKeepFiles(),
                version,
                probe());
    }
}
