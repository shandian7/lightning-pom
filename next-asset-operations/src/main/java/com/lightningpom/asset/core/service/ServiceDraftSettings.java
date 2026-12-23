package com.lightningpom.asset.core.service;

import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import java.util.Map;

/** Environment, restart, log and probe settings of one service draft. */
public record ServiceDraftSettings(
        Map<String, String> environment,
        ServiceRestartPolicy restartPolicy,
        boolean autoStart,
        long logMaxBytes,
        int logKeepFiles,
        ServiceProbe probe) {}
