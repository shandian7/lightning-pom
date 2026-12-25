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
package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Test;

/**
 * The one decision the agent makes about Docker before it has a session: whether to advertise it.
 *
 * <p>None of these tests need an engine. What they pin is the policy around the probe, which is where the
 * interesting failures live: an agent that refuses to start on a machine without Docker, or one that claims
 * the capability anyway and only discovers the truth when an operator asks it to do something.
 */
class AgentDaemonDockerProbeTest {

    @Test
    void anEngineThatAnswersIsAdvertised() {
        DockerDaemon answering = new Engine(null);

        assertTrue(
                AgentDaemon.dockerAvailable(answering),
                "a machine that can answer the version question can serve the docker capability");
    }

    @Test
    void noEngineIsAnAnswerRatherThanAStartupFailure() {
        DockerDaemon absent = new Engine(new DockerUnavailableException(
                "the local docker engine did not answer", new RuntimeException("refused")));

        assertFalse(
                AgentDaemon.dockerAvailable(absent),
                "a machine without Docker is still a machine the agent must run on");
    }

    @Test
    void anUnexpectedFailureAlsoLeavesTheAgentRunning() {
        DockerDaemon broken = new Engine(new IllegalStateException("a bug in the client, not an absent engine"));

        assertFalse(
                AgentDaemon.dockerAvailable(broken),
                "a probe that only survives the exception it expects would take the whole agent down with a"
                        + " client bug, and the operator would lose the machine's session over a feature it"
                        + " may not even use");
    }

    /** An engine whose probe either answers or throws what it was told to. */
    private static final class Engine implements DockerDaemon {

        private final RuntimeException failure;

        Engine(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public DockerDaemon.Version version() {
            if (failure != null) {
                throw failure;
            }
            return new DockerDaemon.Version("1.45", "27.0.3", "linux", "aarch64");
        }

        @Override
        public List<DockerContainersResult.Container> containers() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<DockerImagesResult.Image> images() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<DockerNetworksResult.Network> networks() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<DockerVolumesResult.Volume> volumes() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void perform(DockerContainerAction action, String containerId, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void pullImage(
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<DockerDaemon.Progress> progress,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void removeImage(String image, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void logs(
                String containerId,
                int tail,
                boolean follow,
                Consumer<DockerDaemon.LogChunk> chunks,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerDaemon.ExecSession exec(
                String containerId,
                String user,
                List<String> command,
                Consumer<DockerDaemon.ExecOutput> output,
                IntConsumer exit,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }
    }
}
