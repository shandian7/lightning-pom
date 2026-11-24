package com.lightningpom.core.service;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One constant service the control plane owns (M14). This row is the truth; the agent caches the last definition
 * frame it accepted and keeps the process alive from that cache when the control plane is offline. The
 * environment is the sealed envelope every other secret uses (null when the service names no variables); the
 * frame carries the opened values only to the agent, and no read face returns them.
 */
public record ServiceDefinition(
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

    public ServiceDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(runMode, "runMode");
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        Objects.requireNonNull(restartPolicy, "restartPolicy");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        probe = probe == null ? ServiceProbe.none() : probe;
        if (version < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
    }

    /** The M14 shape: a definition written before probes existed. */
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
                probe,
                editor,
                now);
    }

    /** The M15 edit: the probe travels with the rest of the definition and moves the version exactly once. */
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
                id,
                tenant,
                agentId,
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
                version + 1,
                createdBy,
                createdAt,
                editor,
                now);
    }
}
