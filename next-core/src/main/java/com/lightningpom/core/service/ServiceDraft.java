package com.lightningpom.core.service;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The plaintext shape a service write carries (M14-3). It is validated by building the wire payload it will
 * become, so the frame's bounds and mode-specific rules are the single source of truth rather than a second
 * copy here. The environment is plaintext only inside this draft; the use case seals it before anything is
 * stored, and the payload carries the opened values to the agent alone.
 */
public record ServiceDraft(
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

    public ServiceDraft {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(runMode, "runMode");
        Objects.requireNonNull(restartPolicy, "restartPolicy");
        name = ServiceNames.require(name);
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        probe = probe == null ? ServiceProbe.none() : probe;
    }

    /** The M14 shape: a draft that names no probe. */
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

    /** The validated wire payload for one identity/version; also what the gateway delivers to the agent. */
    public ServiceDefinitionPayload payload(String serviceId, long version) {
        return new ServiceDefinitionPayload(
                serviceId,
                agentId.toString(),
                name,
                runMode,
                mainClass,
                jvmArgs,
                args,
                command,
                scriptId == null ? null : scriptId.toString(),
                workingDirectory,
                environment,
                restartPolicy,
                autoStart,
                logMaxBytes,
                logKeepFiles,
                version,
                probe);
    }
}
