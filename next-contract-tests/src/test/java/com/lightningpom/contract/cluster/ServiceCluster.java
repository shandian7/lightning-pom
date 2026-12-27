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
package com.lightningpom.contract.cluster;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A real multi-service cluster for the wire contract suites: each service is its own Spring application on its
 * own port, sharing one database, exactly as a deployment runs them.
 *
 * <p>This is the "B" shape the split chose over one context pretending to be eight. The alternative - booting a
 * single {@code @SpringBootTest} context and calling another service's routes - cannot prove the two facts these
 * suites exist for: that the gateway forwards a request to the process that owns the route, and that the two
 * processes agree because they read the same rows rather than because they share a JVM.
 *
 * <p>Services are started in the order the caller asks, because Flyway owns the schema: the first service
 * migrates, the rest see an up-to-date baseline. Addresses are assigned before any context starts, so every
 * process can be given its peers' URLs up front.
 */
public final class ServiceCluster implements AutoCloseable {

    /**
     * Cluster members draw ports from a private range instead of the OS ephemeral pool. The ephemeral pool is
     * also where every outbound connection and every other local application gets its ports, and a port picked
     * there was observed being taken by another process while the reserved services were still booting. The
     * cursor starts at a PID-derived offset so parallel test JVMs do not race for the same first port.
     */
    private static final int PORT_RANGE_START = 19_000;

    private static final int PORT_RANGE_SIZE = 5_000;

    private static final AtomicInteger PORT_CURSOR =
            new AtomicInteger(PORT_RANGE_START + (int) (ProcessHandle.current().pid() % PORT_RANGE_SIZE));

    private final Path database;
    private final List<ConfigurableApplicationContext> contexts = new ArrayList<>();
    private final Map<String, ConfigurableApplicationContext> byService = new LinkedHashMap<>();
    private final Map<String, Integer> ports = new LinkedHashMap<>();
    private final Set<String> started = new HashSet<>();

    private ServiceCluster(Path database) {
        this.database = database;
    }

    /**
     * An empty cluster over a fresh temporary database. The file is removed when the cluster closes; a failed
     * start leaves it for the log rather than deleting evidence.
     */
    public static ServiceCluster empty() throws IOException {
        return new ServiceCluster(Files.createTempFile("lightningpom-cluster-", ".db"));
    }

    /** The base URL of a started service. */
    public String baseUrl(String service) {
        return "http://127.0.0.1:" + ports.get(service);
    }

    /**
     * The shared database file. A cross-process suite asserts some facts here rather than through either
     * process's API - "the row exists once" is not observable through a route scoped to the caller's tenant,
     * and reading it from the file both processes wrote keeps the assertion independent of either JVM.
     */
    public Path database() {
        return database;
    }

    /**
     * The Spring context of one started service. Routes and frames are driven over the wire; this accessor is
     * for the narrow seams a test must misbehave through on purpose - for example a dishonest heartbeat that no
     * real agent can send - without pretending the services share one context. The bean still belongs to that
     * service's own context, with that service's own configuration.
     */
    public ConfigurableApplicationContext context(String service) {
        ConfigurableApplicationContext context = byService.get(service);
        if (context == null) {
            throw new IllegalStateException(service + " is not running in this cluster");
        }
        return context;
    }

    /**
     * Reserves an address for a service that will start later.
     *
     * <p>Some services call a peer while they are still starting up (pipeline-build wires its stage-exit
     * acknowledgements against the gateway), so the address has to be known before that peer is running.
     * Reserving first makes every process aware of every other one from the moment it boots.
     */
    public ServiceCluster reserve(String... services) {
        for (String service : services) {
            ports.computeIfAbsent(service, name -> freePort());
        }
        return this;
    }

    /** Starts one service and waits until its health probe answers. */
    public ServiceCluster start(String service, Class<?> application, String... extraProperties) {
        return start(service, application, new Class<?>[0], extraProperties);
    }

    /**
     * Starts one service with additional configuration classes on its context.
     *
     * <p>This is how a contract suite substitutes a deployment component it must not depend on - an offline
     * embedder, a recording gateway - without adding a production switch. The classes join the service's own
     * configuration in the same context, so what is exercised is still the packaged routes and chains.
     */
    public ServiceCluster start(
            String service, Class<?> application, Class<?>[] extraSources, String... extraProperties) {
        if (started.contains(service)) {
            throw new IllegalStateException(service + " is already running in this cluster");
        }
        // A reserved address is reused; an unreserved one is allocated now.
        int port = ports.computeIfAbsent(service, name -> freePort());

        List<String> arguments = new ArrayList<>();
        arguments.add("--server.port=" + port);
        // A service that registers an event listener with a sibling states the address the sibling calls back
        // on; the packaged default is the fixed single-box port, not the reserved one this cluster gave it.
        arguments.add("--lightningpom.remote.callback-url=http://127.0.0.1:" + port);
        // Every packaged jar carries its own application.yml, but here they share one classpath, so the first
        // jar's file would otherwise win and give every context the same spring.application.name. Each
        // service's audit chain is partitioned by that name, so the harness states it the way a separate
        // process's own yml would.
        arguments.add("--spring.application.name=lightningpom-" + service);
        arguments.add("--spring.datasource.url=jdbc:sqlite:" + database.toAbsolutePath());
        arguments.add("--spring.datasource.hikari.maximum-pool-size=8");
        for (Map.Entry<String, Integer> peer : ports.entrySet()) {
            if (!peer.getKey().equals(service)) {
                arguments.add("--lightningpom.remote." + peer.getKey() + ".url=http://127.0.0.1:" + peer.getValue());
            }
        }
        for (String property : extraProperties) {
            arguments.add(property);
        }

        SpringApplicationBuilder builder = new SpringApplicationBuilder(sources(application, extraSources))
                .web(WebApplicationType.SERVLET)
                .properties("spring.main.banner-mode=off");
        ConfigurableApplicationContext context = builder.run(arguments.toArray(String[]::new));
        contexts.add(context);
        byService.put(service, context);
        started.add(service);
        awaitHealth(service, port);
        return this;
    }

    public boolean healthy(String service) {
        try {
            HttpResponse<Void> answer = client().send(
                            HttpRequest.newBuilder(URI.create(baseUrl(service) + "/actuator/health"))
                                    .timeout(Duration.ofSeconds(2))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.discarding());
            return answer.statusCode() == 200;
        } catch (IOException | InterruptedException failure) {
            return false;
        }
    }

    @Override
    public void close() {
        for (ConfigurableApplicationContext context : contexts.reversed()) {
            context.close();
        }
        contexts.clear();
        byService.clear();
        started.clear();
        try {
            Files.deleteIfExists(database);
        } catch (IOException unreadable) {
            // a temporary file in the JVM temp directory; nothing depends on its removal
        }
    }

    private static Class<?>[] sources(Class<?> application, Class<?>[] extraSources) {
        if (extraSources.length == 0) {
            return new Class<?>[] {application};
        }
        Class<?>[] all = new Class<?>[1 + extraSources.length];
        all[0] = application;
        System.arraycopy(extraSources, 0, all, 1, extraSources.length);
        return all;
    }

    private void awaitHealth(String service, int port) {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        String last = "no answer";
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> answer = client().send(
                                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                                        .timeout(Duration.ofSeconds(2))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                last = answer.statusCode() + " " + answer.body();
                if (answer.statusCode() == 200 && answer.body().contains("\"status\":\"UP\"")) {
                    return;
                }
                if (answer.statusCode() == 200 && answer.body().stripLeading().startsWith("<")) {
                    // Every member serves a JSON health endpoint; an HTML 200 means another local process owns
                    // the port. Failing with that sentence beats waiting out the full two minutes.
                    throw new IllegalStateException("another process answered " + service + "'s health probe on port "
                            + port + " with HTTP 200 HTML - the port was taken before the service bound it");
                }
            } catch (IOException unreachable) {
                last = unreachable.getMessage();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for " + service, interrupted);
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for " + service, interrupted);
            }
        }
        throw new IllegalStateException(
                "the packaged " + service + " did not answer its health probe within 120s; last: " + last);
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    /** A port that is free now and not already assigned to another member of this cluster. */
    private int freePort() {
        for (int step = 0; step < PORT_RANGE_SIZE; step++) {
            int candidate =
                    PORT_RANGE_START + Math.floorMod(PORT_CURSOR.getAndIncrement() - PORT_RANGE_START, PORT_RANGE_SIZE);
            if (ports.containsValue(candidate)) {
                continue;
            }
            try (ServerSocket probe = new ServerSocket(candidate)) {
                return candidate;
            } catch (IOException occupied) {
                // Another local process owns it; try the next port in the range.
            }
        }
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException unavailable) {
            throw new IllegalStateException("no free port for a cluster member", unavailable);
        }
    }
}
