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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;

/** A Swarm gateway whose methods fail unless the test overrides the one call it is about. */
class StubDockerSwarmGateway implements DockerSwarmGateway {

    @Override
    public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public void changeService(
            AgentRecord agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            DockerLogListener listener) {
        throw new UnsupportedOperationException("not this test");
    }
}
