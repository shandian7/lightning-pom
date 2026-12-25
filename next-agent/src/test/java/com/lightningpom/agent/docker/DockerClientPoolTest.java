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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.transport.DockerHttpClient;
import com.lightningpom.core.port.DockerUnavailableException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The pool's own claims: one client per purpose built exactly once, a timeout per purpose, and nothing served
 * after the release. The daemon is tested through its answers elsewhere; this is the layer that owns the
 * sockets, so the leak that used to live here is witnessed here.
 */
class DockerClientPoolTest {

    private static DockerClientConfig config() {
        return DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerHost("tcp://127.0.0.1:1")
                .build();
    }

    /**
     * Two concurrent pulls used to each build an {@code ApacheDockerHttpClient}; the loser was overwritten
     * without being closed, leaking its connection pool for the life of the process. Eight threads racing the
     * first call must all get the same client - and the transport must have been built once, which is the
     * stronger half: returning the same instance would also pass if seven builds had been thrown away.
     */
    @Test
    void eightThreadsRacingTheFirstUseBuildOneClient() throws Exception {
        AtomicInteger built = new AtomicInteger();
        try (DockerClientPool pool = new DockerClientPool(config(), timeout -> {
            built.incrementAndGet();
            return new StubTransport();
        })) {
            ExecutorService threads = Executors.newFixedThreadPool(8);
            try {
                List<Future<DockerClient>> racing = new ArrayList<>();
                for (int index = 0; index < 8; index++) {
                    racing.add(threads.submit(pool::listing));
                }
                Set<DockerClient> distinct = new HashSet<>();
                for (Future<DockerClient> future : racing) {
                    distinct.add(future.get(5, TimeUnit.SECONDS));
                }
                assertEquals(1, distinct.size(), "one lazy client, not one per racing thread");
                assertEquals(1, built.get(), "one transport built, not seven discarded");
            } finally {
                threads.shutdownNow();
            }
        }
    }

    /** Each purpose is a separate client because each purpose is a separate timeout. */
    @Test
    void everyPurposeHasItsOwnClientAndItsOwnTimeout() {
        List<Duration> timeouts = new CopyOnWriteArrayList<>();
        Set<DockerClient> clients = ConcurrentHashMap.newKeySet();
        try (DockerClientPool pool = new DockerClientPool(config(), timeout -> {
            timeouts.add(timeout);
            return new StubTransport();
        })) {
            clients.add(pool.listing());
            clients.add(pool.pull());
            clients.add(pool.push());
            clients.add(pool.build());
            clients.add(pool.log());
            clients.add(pool.exec());

            assertEquals(6, clients.size(), "six purposes, six clients");
            assertEquals(
                    Arrays.asList(
                            Duration.ofSeconds(5),
                            Duration.ofMinutes(10),
                            Duration.ofHours(1),
                            Duration.ofHours(1),
                            null,
                            null),
                    timeouts,
                    "a listing fails in seconds, a stream may run for an hour, a log or an exec may be silent");
            assertSame(pool.listing(), pool.listing(), "a second ask is the same client, not a second build");
            assertNotSame(pool.push(), pool.build(), "same timeout, still separate sockets");
        }
    }

    /** A closed pool serves nothing: a getter that built a client after the release would leak it. */
    @Test
    void aClosedPoolRefusesEveryPurpose() {
        DockerClientPool pool = new DockerClientPool(config(), timeout -> new StubTransport());
        pool.listing();
        pool.close();
        pool.close();

        List<Runnable> getters = List.of(pool::listing, pool::pull, pool::push, pool::build, pool::log, pool::exec);
        for (Runnable getter : getters) {
            DockerUnavailableException refused = assertThrows(DockerUnavailableException.class, getter::run);
            assertEquals("the docker client is closed", refused.getMessage());
        }
    }

    /** Answers nothing: these claims are about building and releasing clients, not about the engine. */
    private static final class StubTransport implements DockerHttpClient {

        @Override
        public Response execute(Request request) {
            throw new UnsupportedOperationException("this test never asks the engine anything");
        }

        @Override
        public void close() {}
    }
}
