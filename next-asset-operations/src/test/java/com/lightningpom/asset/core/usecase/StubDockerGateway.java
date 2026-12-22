package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.util.List;
import java.util.function.Consumer;

/** A Docker gateway whose methods fail unless the test overrides the one call it is about. */
class StubDockerGateway implements DockerGateway {

    @Override
    public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public DockerExec openExec(
            AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public void pull(
            AgentRecord agent,
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerPullProgress> progress) {
        throw new UnsupportedOperationException("not this test");
    }

    @Override
    public void removeImage(AgentRecord agent, String image, boolean force) {
        throw new UnsupportedOperationException("not this test");
    }
}
