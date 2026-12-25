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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDraft;
import com.lightningpom.asset.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceProbeKind;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.util.Map;
import java.util.UUID;

record ServiceLogView(UUID serviceId, String text, boolean truncated, int lines) {}

record RuntimeView(
        String desiredState,
        String actualState,
        Long pid,
        Integer exitCode,
        int restartCount,
        String lastError,
        Long reportedAtEpochMillis,
        long definitionVersion,
        String health,
        String probeError) {}

/**
 * View assembly and body-to-draft parsing for the constant-service endpoints, kept out of the controller so it
 * stays a router. Time handling reuses {@code ViewTimes} from {@code PipelineTemplateApi}'s package neighbour.
 */
final class ServiceApiSupport {

    private static final long DEFAULT_LOG_MAX_BYTES = 10L * 1024 * 1024;

    private static final int DEFAULT_LOG_KEEP_FILES = 5;

    private ServiceApiSupport() {}

    static ConstantServiceView view(
            ReadServiceRuntimeUseCase readRuntime, Principal caller, ServiceDefinition definition) {
        // The runtime mirror is read in the caller's own tenant: the definition row says which tenant the
        // service belongs to, and the tenant a request may read in is the caller's, not a row's.
        ServiceRuntime runtime = readRuntime.read(caller, definition.id());
        ServiceProbe probe = definition.probe();
        return new ConstantServiceView(
                definition.id(),
                definition.agentId(),
                definition.name(),
                definition.runMode().name(),
                definition.mainClass(),
                definition.jvmArgs(),
                definition.args(),
                definition.command(),
                definition.scriptId(),
                definition.workingDirectory(),
                definition.environment() != null,
                definition.restartPolicy().name(),
                definition.autoStart(),
                definition.logMaxBytes(),
                definition.logKeepFiles(),
                probe.kind().name(),
                probe.port() == 0 ? null : probe.port(),
                probe.path(),
                probe.intervalSeconds(),
                probe.failureThreshold(),
                definition.version(),
                definition.createdBy(),
                definition.createdAt().toEpochMilli(),
                definition.updatedBy(),
                definition.updatedAt().toEpochMilli(),
                runtime == null
                        ? null
                        : new RuntimeView(
                                runtime.desiredState().name(),
                                runtime.actualState().name(),
                                runtime.pid(),
                                runtime.exitCode(),
                                runtime.restartCount(),
                                runtime.lastError(),
                                ViewTimes.epochMilli(runtime.reportedAt()),
                                runtime.definitionVersion(),
                                runtime.health().name(),
                                runtime.probeError()));
    }

    /**
     * The one body shape for create and edit. The environment is plaintext here and only here: the use case seals
     * it before a row exists, and no read view returns a value. A missing restart policy is {@code ON_FAILURE},
     * a missing log quota is the documented 10 MiB by 5, and {@code autoStart} is off unless asked for.
     */
    static ServiceDraft draft(ServiceBody body) {
        return new ServiceDraft(
                AgentId.parse(body.agentId()).value(),
                body.name(),
                runMode(body.runMode()),
                body.mainClass(),
                body.jvmArgs(),
                body.args(),
                body.command(),
                body.scriptId() == null || body.scriptId().isBlank() ? null : Uuids.service(body.scriptId()),
                body.workingDirectory(),
                body.environment() == null ? Map.of() : body.environment(),
                restartPolicy(body.restartPolicy()),
                Boolean.TRUE.equals(body.autoStart()),
                body.logMaxBytes() == null ? DEFAULT_LOG_MAX_BYTES : body.logMaxBytes(),
                body.logKeepFiles() == null ? DEFAULT_LOG_KEEP_FILES : body.logKeepFiles(),
                probe(body));
    }

    /** A missing probe is {@code NONE}; every other value is validated by the wire record itself. */
    static ServiceProbe probe(ServiceBody body) {
        ServiceProbeKind kind = probeKind(body.probeKind());
        if (kind == ServiceProbeKind.NONE) {
            return ServiceProbe.none();
        }
        if (body.probePort() == null) {
            throw new IllegalArgumentException("probePort is required for a " + kind + " probe");
        }
        int interval = body.probeIntervalSeconds() == null ? 30 : body.probeIntervalSeconds();
        int threshold = body.probeFailureThreshold() == null ? 3 : body.probeFailureThreshold();
        if (kind == ServiceProbeKind.TCP) {
            return ServiceProbe.tcp(body.probePort(), interval, threshold);
        }
        return ServiceProbe.http(body.probePort(), body.probePath(), interval, threshold);
    }

    private static ServiceProbeKind probeKind(String text) {
        if (text == null || text.isBlank()) {
            return ServiceProbeKind.NONE;
        }
        try {
            return ServiceProbeKind.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("probeKind must be one of NONE, TCP, HTTP");
        }
    }

    private static ServiceRunMode runMode(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("runMode is required");
        }
        try {
            return ServiceRunMode.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("runMode must be one of JAR, FILE, SCRIPT");
        }
    }

    private static ServiceRestartPolicy restartPolicy(String text) {
        if (text == null || text.isBlank()) {
            return ServiceRestartPolicy.ON_FAILURE;
        }
        try {
            return ServiceRestartPolicy.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("restartPolicy must be one of ON_FAILURE, ALWAYS, NEVER");
        }
    }
}
