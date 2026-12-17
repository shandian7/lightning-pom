package com.lightningpom.agent;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/** Connection identity and enrollment settings of one agent process. */
public record AgentConnection(
        URI controlPlane,
        String agentName,
        Path dataDirectory,
        Duration attemptTimeout,
        boolean unsecuredOverride,
        String enrollmentCode) {}
