package com.lightningpom.protocol;

import java.util.Map;

/** Environment, restart and log settings of one service definition payload. */
public record SvcPayloadRuntime(
        Map<String, String> environment,
        ServiceRestartPolicy restartPolicy,
        boolean autoStart,
        long logMaxBytes,
        int logKeepFiles) {}
