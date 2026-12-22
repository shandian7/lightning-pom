package com.lightningpom.asset.core.service;

import java.util.UUID;

/** How one service draft launches: class/jar/script and working directory. */
public record ServiceDraftLaunch(
        String mainClass, String jvmArgs, String args, String command, UUID scriptId, String workingDirectory) {}
