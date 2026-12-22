package com.lightningpom.asset.core.service;

import com.lightningpom.protocol.ServiceRunMode;
import java.util.UUID;

/** How one service definition launches: mode, class/jvm/args/command, script and directory. */
public record ServiceLaunchConfig(
        ServiceRunMode runMode,
        String mainClass,
        String jvmArgs,
        String args,
        String command,
        UUID scriptId,
        String workingDirectory) {}
