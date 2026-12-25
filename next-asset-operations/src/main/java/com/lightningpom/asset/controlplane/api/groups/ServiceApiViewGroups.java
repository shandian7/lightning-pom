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
package com.lightningpom.asset.controlplane.api.groups;

import java.util.Map;
import java.util.UUID;

public final class ServiceApiViewGroups {

    private ServiceApiViewGroups() {}

    public record SvcViewIdentity(UUID id, UUID agentId, String name, String runMode) {}

    public record SvcViewLaunch(
            String mainClass, String jvmArgs, String args, String command, UUID scriptId, String workingDirectory) {}

    public record SvcViewRuntime(
            boolean hasEnvironment, String restartPolicy, boolean autoStart, long logMaxBytes, int logKeepFiles) {}

    public record SvcViewProbe(
            String probeKind,
            Integer probePort,
            String probePath,
            int probeIntervalSeconds,
            int probeFailureThreshold) {}

    public record SvcViewAudit(
            long version, String createdBy, long createdAtEpochMillis, String updatedBy, long updatedAtEpochMillis) {}

    public record SvcBodyTarget(String agentId, String name, String runMode) {}

    public record SvcBodyLaunch(
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            String scriptId,
            String workingDirectory,
            Map<String, String> environment) {}

    public record SvcBodyPolicy(String restartPolicy, Boolean autoStart, Long logMaxBytes, Integer logKeepFiles) {}

    public record SvcBodyProbe(
            String probeKind,
            Integer probePort,
            String probePath,
            Integer probeIntervalSeconds,
            Integer probeFailureThreshold) {}
}
