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
