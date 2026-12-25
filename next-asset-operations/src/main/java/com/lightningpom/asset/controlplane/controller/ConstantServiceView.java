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
package com.lightningpom.asset.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcViewAudit;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcViewIdentity;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcViewLaunch;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcViewProbe;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcViewRuntime;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
record ConstantServiceView(
        @JsonUnwrapped SvcViewIdentity identity,
        @JsonUnwrapped SvcViewLaunch launch,
        @JsonUnwrapped SvcViewRuntime runtimeSettings,
        @JsonUnwrapped SvcViewProbe probe,
        @JsonUnwrapped SvcViewAudit audit,
        RuntimeView runtime) {
    public ConstantServiceView(
            UUID id,
            UUID agentId,
            String name,
            String runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            boolean hasEnvironment,
            String restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            String probeKind,
            Integer probePort,
            String probePath,
            int probeIntervalSeconds,
            int probeFailureThreshold,
            long version,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis,
            RuntimeView runtime) {
        this(
                new SvcViewIdentity(id, agentId, name, runMode),
                new SvcViewLaunch(mainClass, jvmArgs, args, command, scriptId, workingDirectory),
                new SvcViewRuntime(hasEnvironment, restartPolicy, autoStart, logMaxBytes, logKeepFiles),
                new SvcViewProbe(probeKind, probePort, probePath, probeIntervalSeconds, probeFailureThreshold),
                new SvcViewAudit(version, createdBy, createdAtEpochMillis, updatedBy, updatedAtEpochMillis),
                runtime);
    }

    public UUID id() {
        return identity.id();
    }

    public UUID agentId() {
        return identity.agentId();
    }

    public String name() {
        return identity.name();
    }

    public String runMode() {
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

    public boolean hasEnvironment() {
        return runtimeSettings.hasEnvironment();
    }

    public String restartPolicy() {
        return runtimeSettings.restartPolicy();
    }

    public boolean autoStart() {
        return runtimeSettings.autoStart();
    }

    public long logMaxBytes() {
        return runtimeSettings.logMaxBytes();
    }

    public int logKeepFiles() {
        return runtimeSettings.logKeepFiles();
    }

    public String probeKind() {
        return probe.probeKind();
    }

    public Integer probePort() {
        return probe.probePort();
    }

    public String probePath() {
        return probe.probePath();
    }

    public int probeIntervalSeconds() {
        return probe.probeIntervalSeconds();
    }

    public int probeFailureThreshold() {
        return probe.probeFailureThreshold();
    }

    public long version() {
        return audit.version();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public long createdAtEpochMillis() {
        return audit.createdAtEpochMillis();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public long updatedAtEpochMillis() {
        return audit.updatedAtEpochMillis();
    }
}
