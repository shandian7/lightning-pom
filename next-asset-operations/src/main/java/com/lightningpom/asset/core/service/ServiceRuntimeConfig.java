package com.lightningpom.asset.core.service;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;

/** Sealed environment, restart, log and probe settings of one service definition. */
public record ServiceRuntimeConfig(
        SealedSecret environment,
        ServiceRestartPolicy restartPolicy,
        boolean autoStart,
        long logMaxBytes,
        int logKeepFiles,
        ServiceProbe probe) {}
