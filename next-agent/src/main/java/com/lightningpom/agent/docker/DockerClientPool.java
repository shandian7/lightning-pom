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
package com.lightningpom.agent.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import com.github.dockerjava.transport.DockerHttpClient;
import com.lightningpom.core.port.DockerUnavailableException;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The six clients this daemon talks to the engine through, each built on first use and closed once.
 *
 * <p>They are separate because their response timeouts are separate facts: a listing must fail in seconds, a
 * pull or a build is a stream that may legitimately run for an hour, and a followed log or an interactive exec
 * may be silent indefinitely while healthy. One client with one timeout would either abort a healthy stream or
 * let a dead socket park a listing.
 *
 * <p>Every getter and {@link #close()} hold the same monitor. Two concurrent pulls used to race the lazy
 * initialisation: each saw null, each built an {@code ApacheDockerHttpClient}, and the one assigned second
 * overwrote the first without closing it - a connection pool and its sockets leaked for the life of the
 * process. Sharing one monitor is what makes "built exactly once" and "closed exactly once" the same claim.
 */
final class DockerClientPool implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(5);

    /**
     * A pull is a stream, not one answer: the engine can go quiet between layer ticks for longer than a
     * listing ever should, and the listing timeout would abort a healthy download. Ten minutes is the
     * transport's own ceiling; the control plane's pull deadline is the one that decides for the operator.
     */
    private static final Duration PULL_RESPONSE_TIMEOUT = Duration.ofMinutes(10);

    /**
     * A build's response stream is as long-lived as the build; an hour of response timeout is the transport's
     * backstop, while the job's own deadline is what decides for the operator.
     */
    private static final Duration BUILD_RESPONSE_TIMEOUT = Duration.ofHours(1);

    /** Null means "read the platform configuration on first use"; tests name a host instead. */
    private final DockerClientConfig configured;

    /** Null means the real Apache transport; a test injects one to answer the engine API itself. */
    private final Function<Duration, DockerHttpClient> transports;

    private final Slot listing = new Slot(RESPONSE_TIMEOUT);
    private final Slot pull = new Slot(PULL_RESPONSE_TIMEOUT);
    private final Slot push = new Slot(BUILD_RESPONSE_TIMEOUT);
    private final Slot build = new Slot(BUILD_RESPONSE_TIMEOUT);

    /**
     * A followed log has no response timeout on purpose: a container that logs once an hour is still a healthy
     * stream, and the end of a stream is a cancel, a session close or the container stopping - not a read that
     * went quiet. A broken engine still fails through the connection timeout.
     */
    private final Slot log = new Slot(null);

    /**
     * A running exec is the same shape: an interactive process can be silent indefinitely while it waits for
     * input, so the listing's five-second response timeout would abort a healthy session.
     */
    private final Slot exec = new Slot(null);

    /** Guarded by this pool's monitor, which every getter and {@link #close()} holds. */
    private boolean closed;

    DockerClientPool() {
        this(null, null);
    }

    /** The seam a test uses to point the real client at a socket this process owns. */
    DockerClientPool(DockerClientConfig configured) {
        this(configured, null);
    }

    /**
     * The second seam: a test can answer the engine API without a socket, which is the only way to exercise
     * the exec start handshake on a machine without Docker. Production always passes null.
     */
    DockerClientPool(DockerClientConfig configured, Function<Duration, DockerHttpClient> transports) {
        this.configured = configured;
        this.transports = transports;
    }

    DockerClient listing() {
        return listing.get();
    }

    DockerClient pull() {
        return pull.get();
    }

    DockerClient push() {
        return push.get();
    }

    DockerClient build() {
        return build.get();
    }

    DockerClient log() {
        return log.get();
    }

    DockerClient exec() {
        return exec.get();
    }

    private final Object lock = new Object();

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
            for (Slot slot : List.of(log, push, build, pull, exec, listing)) {
                slot.close();
            }
        }
    }

    private DockerClient newClient(Duration responseTimeout) {
        DockerClientConfig config = configured != null
                ? configured
                : DefaultDockerClientConfig.createDefaultConfigBuilder().build();
        DockerHttpClient http = transports != null
                ? Objects.requireNonNull(transports.apply(responseTimeout), "transport")
                : new ApacheDockerHttpClient.Builder()
                        .dockerHost(config.getDockerHost())
                        .sslConfig(config.getSSLConfig())
                        .connectionTimeout(CONNECT_TIMEOUT)
                        .responseTimeout(responseTimeout)
                        .build();
        return DockerClientImpl.getInstance(config, http);
    }

    /** One purpose's client. Its getter and its release both run under the pool's monitor, never its own. */
    private final class Slot {

        private final Duration responseTimeout;
        private DockerClient client;

        Slot(Duration responseTimeout) {
            this.responseTimeout = responseTimeout;
        }

        DockerClient get() {
            synchronized (lock) {
                if (closed) {
                    throw new DockerUnavailableException("the docker client is closed", null);
                }
                if (client == null) {
                    client = newClient(responseTimeout);
                }
                return client;
            }
        }

        void close() {
            if (client != null) {
                try {
                    client.close();
                } catch (IOException | RuntimeException bestEffortFailure) {
                    // Closing a client whose socket is already gone is not a failure worth reporting: the
                    // process is on its way out and every route through here has already been answered.

                    System.getLogger(DockerClientPool.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
                client = null;
            }
        }
    }
}
