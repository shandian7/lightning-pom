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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One constant service the control plane owns. This row is the truth; the agent caches the last definition
 * frame it accepted and keeps the process alive from that cache when the control plane is offline. The
 * environment is the sealed envelope every other secret uses (null when the service names no variables); the
 * frame carries the opened values only to the agent, and no read face returns them.
 *
 * <p>The 22 flat components are grouped into identity, launch, runtime and versionInfo; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record ServiceDefinition(
        ServiceIdentity identity,
        ServiceLaunchConfig launch,
        ServiceRuntimeConfig runtime,
        ServiceVersionInfo versionInfo) {

    public ServiceDefinition {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(launch, "launch");
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(versionInfo, "versionInfo");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.agentId(), "agentId");
        Objects.requireNonNull(identity.name(), "name");
        Objects.requireNonNull(launch.runMode(), "runMode");
        Objects.requireNonNull(launch.workingDirectory(), "workingDirectory");
        Objects.requireNonNull(runtime.restartPolicy(), "restartPolicy");
        Objects.requireNonNull(versionInfo.createdBy(), "createdBy");
        Objects.requireNonNull(versionInfo.createdAt(), "createdAt");
        Objects.requireNonNull(versionInfo.updatedBy(), "updatedBy");
        Objects.requireNonNull(versionInfo.updatedAt(), "updatedAt");
        runtime = new ServiceRuntimeConfig(
                runtime.environment(),
                runtime.restartPolicy(),
                runtime.autoStart(),
                runtime.logMaxBytes(),
                runtime.logKeepFiles(),
                runtime.probe() == null ? ServiceProbe.none() : runtime.probe());
        if (versionInfo.version() < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
    }

    public ServiceDefinition(
            UUID id,
            TenantId tenant,
            UUID agentId,
            String name,
            ServiceRunMode runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            SealedSecret environment,
            ServiceRestartPolicy restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            ServiceProbe probe,
            long version,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt) {
        this(
                new ServiceIdentity(id, tenant, agentId, name),
                new ServiceLaunchConfig(runMode, mainClass, jvmArgs, args, command, scriptId, workingDirectory),
                new ServiceRuntimeConfig(environment, restartPolicy, autoStart, logMaxBytes, logKeepFiles, probe),
                new ServiceVersionInfo(version, createdBy, createdAt, updatedBy, updatedAt));
    }

    /** A definition written before probes existed. */
    public ServiceDefinition(
            UUID id,
            TenantId tenant,
            UUID agentId,
            String name,
            ServiceRunMode runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            SealedSecret environment,
            ServiceRestartPolicy restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            long version,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt) {
        this(
                id,
                tenant,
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
                ServiceProbe.none(),
                version,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt);
    }

    public UUID id() {
        return identity.id();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public UUID agentId() {
        return identity.agentId();
    }

    public String name() {
        return identity.name();
    }

    public ServiceRunMode runMode() {
        return launch.runMode();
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

    public SealedSecret environment() {
        return runtime.environment();
    }

    public ServiceRestartPolicy restartPolicy() {
        return runtime.restartPolicy();
    }

    public boolean autoStart() {
        return runtime.autoStart();
    }

    public long logMaxBytes() {
        return runtime.logMaxBytes();
    }

    public int logKeepFiles() {
        return runtime.logKeepFiles();
    }

    public ServiceProbe probe() {
        return runtime.probe();
    }

    public long version() {
        return versionInfo.version();
    }

    public String createdBy() {
        return versionInfo.createdBy();
    }

    public Instant createdAt() {
        return versionInfo.createdAt();
    }

    public String updatedBy() {
        return versionInfo.updatedBy();
    }

    public Instant updatedAt() {
        return versionInfo.updatedAt();
    }

    /** The same row one edit later: the version moves forward and the envelope is replaced wholesale. */
    public ServiceDefinition updated(
            String newName,
            ServiceRunMode newMode,
            String newMainClass,
            String newJvmArgs,
            String newArgs,
            String newCommand,
            UUID newScriptId,
            String newWorkingDirectory,
            SealedSecret newEnvironment,
            ServiceRestartPolicy newPolicy,
            boolean newAutoStart,
            long newLogMaxBytes,
            int newLogKeepFiles,
            String editor,
            Instant now) {
        return updated(
                newName,
                newMode,
                newMainClass,
                newJvmArgs,
                newArgs,
                newCommand,
                newScriptId,
                newWorkingDirectory,
                newEnvironment,
                newPolicy,
                newAutoStart,
                newLogMaxBytes,
                newLogKeepFiles,
                probe(),
                editor,
                now);
    }

    /** The edited shape: the probe travels with the rest of the definition and moves the version exactly once. */
    public ServiceDefinition updated(
            String newName,
            ServiceRunMode newMode,
            String newMainClass,
            String newJvmArgs,
            String newArgs,
            String newCommand,
            UUID newScriptId,
            String newWorkingDirectory,
            SealedSecret newEnvironment,
            ServiceRestartPolicy newPolicy,
            boolean newAutoStart,
            long newLogMaxBytes,
            int newLogKeepFiles,
            ServiceProbe newProbe,
            String editor,
            Instant now) {
        return new ServiceDefinition(
                id(),
                tenant(),
                agentId(),
                newName,
                newMode,
                newMainClass,
                newJvmArgs,
                newArgs,
                newCommand,
                newScriptId,
                newWorkingDirectory,
                newEnvironment,
                newPolicy,
                newAutoStart,
                newLogMaxBytes,
                newLogKeepFiles,
                newProbe,
                version() + 1,
                createdBy(),
                createdAt(),
                editor,
                now);
    }
}
