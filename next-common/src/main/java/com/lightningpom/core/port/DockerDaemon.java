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
package com.lightningpom.core.port;

import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * The Docker engine running on the machine the agent is installed on.
 *
 * <p>One port for every question the control plane can put to the engine: is there one and which, what it
 * holds, what it should do, and what a container is saying. The control plane never learns that a Docker
 * client exists; the answer is also what the agent advertises as the {@code docker} capability — a promise
 * backed by code that can reach the socket, not by a jar on the classpath.
 *
 * @see <a href="docs/API.md">API contract</a>
 */
public interface DockerDaemon {

    /**
     * Asks the engine who it is.
     *
     * @throws DockerUnavailableException when there is no engine, or it did not answer in time
     */
    Version version();

    /**
     * The containers on this machine, including stopped ones - an operator looking for a crashed service
     * is the ordinary reason this list is opened, and a running-only list would answer a different question.
     */
    List<DockerContainersResult.Container> containers();

    List<DockerImagesResult.Image> images();

    List<DockerNetworksResult.Network> networks();

    List<DockerVolumesResult.Volume> volumes();

    /**
     * Carries out one transition. Returns when the engine accepted it; the caller reads the list again if it
     * needs the resulting state, because an engine answers a pause before the container has gone quiet.
     *
     * @throws DockerUnavailableException when the engine did not accept the action, including "no such container"
     */
    void perform(DockerContainerAction action, String containerId, boolean force);

    /**
     * Pulls one image and reports the engine's own progress until it finishes.
     *
     * @param registryHost the registry the credential belongs to; null when there is no credential
     * @param credentials null for a public image
     * @param cancelled the control plane's stop signal; polled on every progress item so a pull it gave up on
     *     does not keep downloading on this machine until the socket dies
     * @throws DockerUnavailableException when the pull did not finish, including an engine refusal, a stop or
     *     the implementation's own ceiling
     */
    void pullImage(
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<Progress> progress,
            BooleanSupplier cancelled);

    /** Deletes one image; {@code force} is what removes an image containers still reference. */
    void removeImage(String image, boolean force);

    /**
     * Streams one container's logs: the newest {@code tail} lines, then - when {@code follow} is true - every
     * line the container writes until it stops, the control plane cancels, or the session closes.
     *
     * <p>Unlike every other method here this one runs for as long as the operator keeps the drawer open, so it
     * must not borrow the short response timeout the listings use and must not hold the session's reader
     * thread. The implementation returns normally when the stream ended by itself and may throw
     * {@link DockerUnavailableException} when the engine failed, was interrupted, or stopped because
     * {@code cancelled} became true; the caller owns the frame that says which of those happened.
     *
     * @param cancelled polled between engine frames; when it answers true the implementation closes the
     *     engine connection instead of draining a stream nobody reads
     */
    void logs(String containerId, int tail, boolean follow, Consumer<LogChunk> chunks, BooleanSupplier cancelled);

    /**
     * Opens one interactive program inside a container: a process with argv, a stdin the caller can write,
     * and the two output pipes.
     *
     * <p>The call creates the engine's exec object and returns immediately with a handle; {@link
     * ExecSession#start()} runs it on the caller's thread and returns when the process ended or the session
     * was cancelled. Separating the two is what lets the session register the request before the long call and
     * still answer an input that arrives while the engine is opening.
     *
     * <p>{@code command} is argv, never a shell string: every element is one argument the engine receives.
     * {@code user} null or blank means the container's configured user. Output is decoded as UTF-8 and split
     * nowhere here - the caller owns the protocol's frame ceiling - but empty frames are dropped.
     *
     * <p>{@code cancelled} is polled while the process runs; when it answers true the implementation closes the
     * engine stream and stops the process as far as the engine API allows. The exit consumer is told the code
     * once, after the process ended, and {@code DockerExecExit.UNKNOWN_EXIT_CODE} when the engine no longer
     * reports one after that stop. A start that failed for any other reason throws {@link
     * DockerUnavailableException}; cancellation is a normal end, not a failure.
     */
    ExecSession exec(
            String containerId,
            String user,
            List<String> command,
            Consumer<ExecOutput> output,
            IntConsumer exit,
            BooleanSupplier cancelled);

    /**
     * One live exec process. Every method may be called from any thread; the implementation serializes its own
     * engine access.
     */
    interface ExecSession extends AutoCloseable {

        /**
         * Runs the process to its end on the calling thread and reports the exit code to the consumer the
         * session was opened with. Returns normally when the process ended or was cancelled.
         */
        void start();

        /** Writes one already-validated text to the process's stdin as UTF-8. */
        void input(String text);

        /** Closes stdin, which is an end of input rather than an end of the process. Idempotent. */
        void closeInput();

        /** Stops the session: closes both streams and asks the engine to stop the process, best effort. */
        void cancel();

        /**
         * Releases the engine stream and stdin. Safe after {@link #start()} returned, after {@link #cancel()},
         * and more than once.
         */
        @Override
        void close();
    }

    /**
     * One decoded engine frame from an exec process. The text is already UTF-8; the caller splits it at the
     * protocol's ceiling rather than the engine doing so, because only the caller knows the frame budget.
     */
    record ExecOutput(DockerExecStream stream, String text) {

        public ExecOutput {
            Objects.requireNonNull(stream, "stream");
            Objects.requireNonNull(text, "text");
            if (text.isEmpty()) {
                throw new IllegalArgumentException("an exec output frame must not be empty");
            }
        }
    }

    /** One decoded engine log frame. Empty frames are dropped by the implementation rather than sent. */
    record LogChunk(String text) {

        public LogChunk {
            Objects.requireNonNull(text, "text");
            if (text.isEmpty()) {
                throw new IllegalArgumentException("a log chunk must not be empty");
            }
        }
    }

    /** One layer's tick, with the request id added by the session that owns the request. */
    record Progress(String status, long current, long total) {}

    /**
     * What the engine says about itself. Fields the engine omitted are empty strings rather than null:
     * an older engine that does not report one of them is still an engine that answered.
     */
    record Version(String apiVersion, String engineVersion, String operatingSystem, String architecture) {

        public Version {
            Objects.requireNonNull(apiVersion, "apiVersion");
            Objects.requireNonNull(engineVersion, "engineVersion");
            Objects.requireNonNull(operatingSystem, "operatingSystem");
            Objects.requireNonNull(architecture, "architecture");
        }
    }
}
