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
package com.lightningpom.agent.session;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import java.util.ArrayList;
import java.util.List;

/**
 * What this agent will actually do, announced before any request is made. A capability is a promise about code
 * that exists, so {@code files} appears only when roots are configured, {@code docker} only when the startup
 * probe reached the local engine, and {@code build}/{@code build.docker}/{@code build.svn} follow the daemon's
 * own answers.
 */
final class AgentSessionCapabilities {

    private AgentSessionCapabilities() {}

    static List<String> of(
            AgentFileRoles files,
            DockerDaemon docker,
            DockerSwarmDaemon swarm,
            BuildDaemon build,
            boolean upgrade,
            boolean execPolicy) {
        List<String> advertised = new ArrayList<>(
                List.of("exec", "heartbeat", "command-abort", "running-commands", "stage-activity", "process.run"));
        if (files.advertisesFiles()) {
            advertised.add("files");
            advertised.add("transfer-reconcile");
        }
        if (docker != null) {
            advertised.add("docker");
        }
        if (swarm != null) {
            // A second promise: this agent knows the Swarm frames, so a Swarm request is not sent into the
            // quiet of an agent that would ignore the code and leave the operator waiting for a timeout.
            // It says nothing about this machine being a Swarm manager - that is the engine's answer to give,
            // and a worker answers SWARM_UNAVAILABLE.
            advertised.add("docker.swarm");
        }
        if (build != null) {
            advertised.add("build");
            if (build.supportsDocker()) {
                // A container build is a second promise: the machine can clone (build) and its engine answered
                // the startup probe (build.docker). A runner without Docker keeps advertising build only.
                advertised.add("build.docker");
            }
            if (build.supportsSvn()) {
                // Same rule for the system svn client: the startup probe is the only evidence that build.svn
                // is a promise and not a jar on the classpath.
                advertised.add("build.svn");
            }
        }
        if (upgrade) {
            // A local anchor is configured and staging is writable: this machine can verify and install a
            // signed package. An agent without the key never claims it, so an offer is refused at the open.
            advertised.add("agent.upgrade");
        }
        if (execPolicy) {
            // Local roots and an enforcing policy are both in place: the machine can be sent a root-scoped
            // dispatch and will refuse anything outside what the operator declared. Until then the control
            // plane refuses the dispatch by name rather than assuming a boundary the machine never stated.
            advertised.add("exec.policy");
        }
        return List.copyOf(advertised);
    }
}
