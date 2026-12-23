package com.lightningpom.asset.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcBodyLaunch;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcBodyPolicy;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcBodyProbe;
import com.lightningpom.asset.controlplane.api.groups.ServiceApiViewGroups.SvcBodyTarget;
import java.util.Map;

@SuppressWarnings("PMD.ExcessiveParameterList")
record ServiceBody(
        @JsonUnwrapped SvcBodyTarget target,
        @JsonUnwrapped SvcBodyLaunch launch,
        @JsonUnwrapped SvcBodyPolicy policy,
        @JsonUnwrapped SvcBodyProbe probe) {
    public ServiceBody(
            String agentId,
            String name,
            String runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            String scriptId,
            String workingDirectory,
            Map<String, String> environment,
            String restartPolicy,
            Boolean autoStart,
            Long logMaxBytes,
            Integer logKeepFiles,
            String probeKind,
            Integer probePort,
            String probePath,
            Integer probeIntervalSeconds,
            Integer probeFailureThreshold) {
        this(
                new SvcBodyTarget(agentId, name, runMode),
                new SvcBodyLaunch(mainClass, jvmArgs, args, command, scriptId, workingDirectory, environment),
                new SvcBodyPolicy(restartPolicy, autoStart, logMaxBytes, logKeepFiles),
                new SvcBodyProbe(probeKind, probePort, probePath, probeIntervalSeconds, probeFailureThreshold));
    }

    public String agentId() {
        return target.agentId();
    }

    public String name() {
        return target.name();
    }

    public String runMode() {
        return target.runMode();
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

    public String scriptId() {
        return launch.scriptId();
    }

    public String workingDirectory() {
        return launch.workingDirectory();
    }

    public Map<String, String> environment() {
        return launch.environment();
    }

    public String restartPolicy() {
        return policy.restartPolicy();
    }

    public Boolean autoStart() {
        return policy.autoStart();
    }

    public Long logMaxBytes() {
        return policy.logMaxBytes();
    }

    public Integer logKeepFiles() {
        return policy.logKeepFiles();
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

    public Integer probeIntervalSeconds() {
        return probe.probeIntervalSeconds();
    }

    public Integer probeFailureThreshold() {
        return probe.probeFailureThreshold();
    }
}
