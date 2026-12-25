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

import static com.lightningpom.core.pipeline.PipelineRetry.Backoff;
import static com.lightningpom.core.pipeline.PipelineRetry.On;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.runner.RunnerDaemon;
import com.lightningpom.runner.RunnerSettings;
import com.lightningpom.system.SystemConfigApplication;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The backlog's retry semantics, end to end against a real engine.
 *
 * <p>The session layer already proves its own half ({@code ReconnectPolicyTest}, {@code AgentSessionRetryTest},
 * and the daemon reconnect contract); the control plane's executor already proves its own half
 * ({@code PipelineExecutorChainTest}). What neither can say is what happens when the engine itself fails the
 * first attempt: this suite drives a real control plane, a real {@link AgentSessionClient} speaking the shipped
 * protocol, and the shipped {@link SystemBuildDaemon} checking out of a real {@code svnserve}. A loopback front
 * cuts the first checkout mid-transfer, the stage fails, the executor's configured retry re-arms it, and the
 * second attempt goes through the same front now whole - so the run succeeds only because the control plane
 * retried the task and the agent was still there to run it.
 *
 * <p>It is opt-in like the other real-engine suites: the default gates carry no Subversion installation, so the
 * class steps aside unless {@code svn}, {@code svnadmin} and {@code svnserve} are on PATH. The claim it defers is
 * recorded in {@code ConditionalTestInventoryTest}.
 */
@Tag("standalone-delivery")
class PipelineBuildRetryRealEngineClusterIT {

    private static final Duration ENGINE_PATIENCE = Duration.ofSeconds(60);

    @TempDir
    Path work;

    private final EnrollmentCodeStore codes = ClusterHolder.pipelineContext.getBean(EnrollmentCodeStore.class);
    private final RegisterRunnerUseCase register = ClusterHolder.pipelineContext.getBean(RegisterRunnerUseCase.class);
    private final CreateGitRepositoryUseCase repositories =
            ClusterHolder.pipelineContext.getBean(CreateGitRepositoryUseCase.class);
    private final CreateBuildConfigUseCase builds =
            ClusterHolder.pipelineContext.getBean(CreateBuildConfigUseCase.class);
    private final ManagePipelinesUseCase pipelines =
            ClusterHolder.pipelineContext.getBean(ManagePipelinesUseCase.class);
    private final RunPipelineUseCase runs = ClusterHolder.pipelineContext.getBean(RunPipelineUseCase.class);
    private final PipelineStore store = ClusterHolder.pipelineContext.getBean(PipelineStore.class);
    private final BuildRunStore buildRuns = ClusterHolder.pipelineContext.getBean(BuildRunStore.class);

    @Test
    void aFailedFirstAttemptIsRetriedAndTheSecondOneRuns() throws Exception {
        assumeTrue(
                commandAnswers("svn", "--version", "--quiet")
                        && commandAnswers("svnadmin", "--version", "--quiet")
                        && commandAnswers("svnserve", "--version", "--quiet"),
                "the real-engine retry needs svn, svnadmin and svnserve on PATH; the default gates have none");

        TenantId tenant = new TenantId(UUID.randomUUID());
        Principal operator = new Principal("operator", tenant, Set.of(Role.OWNER));
        Instant now = Instant.now();

        SvnServer svn = SvnServer.start(work);
        try (OneShotSeveringProxy front = OneShotSeveringProxy.fronting(svn.port())) {
            String repositoryUrl = "svn://127.0.0.1:" + front.port() + "/acme";
            RunnerHandle runner = startRealRunner(tenant);

            GitRepository repository = repositories.create(
                    operator,
                    tenant,
                    "SVN",
                    null,
                    null,
                    "build-password",
                    null,
                    repositoryUrl,
                    "build-user",
                    null,
                    null,
                    now);
            BuildConfig config = builds.create(
                    operator,
                    tenant,
                    "real-svn-build",
                    repository.id(),
                    "HEAD",
                    "cp hello.txt built.txt",
                    List.of("built.txt"),
                    7,
                    now);

            PipelineStageOrchestration orchestration = new PipelineStageOrchestration(
                    null,
                    null,
                    new PipelineRetry(2, Backoff.FIXED, 0, 0, List.of(On.FAILED), null),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
            PipelineStageConfig stageConfig = PipelineStageConfig.build(config.id());
            PipelineDraft.Stage stage = new PipelineDraft.Stage(
                    "build",
                    PipelineStageKind.BUILD,
                    0,
                    1,
                    stageConfig,
                    PipelineJson.writeConfig(stageConfig),
                    PipelineFailurePolicy.STOP_PIPELINE,
                    PipelineRunIf.ON_SUCCESS,
                    120,
                    true,
                    null,
                    List.of(),
                    orchestration);
            PipelineDefinition definition = pipelines.create(
                    operator,
                    tenant,
                    new PipelineDraft(
                            "retry-real-engine", "d", true, List.of(stage), PipelineDefinitionOptions.v2Defaults()),
                    now);

            UUID runId = startUntilQueued(operator, tenant, definition.id());

            await().atMost(ENGINE_PATIENCE)
                    .pollInterval(Duration.ofSeconds(1))
                    .alias("the run reaches a terminal state")
                    .until(() -> store.findRun(tenant.value(), runId)
                            .map(run -> run.status().isTerminal())
                            .orElse(false));

            PipelineRun run = store.findRun(tenant.value(), runId).orElseThrow();
            List<PipelineStageRun> diagnosed = store.stages(tenant.value(), runId);
            assertEquals(
                    PipelineRunStatus.SUCCEEDED,
                    run.status(),
                    "the retried build should succeed once the front stops cutting the cable; stages="
                            + diagnosed.stream()
                                    .map(row -> row.rowRole() + ":"
                                            + row.execution().lastFailureCode() + ":attempt=" + row.currentAttempt())
                                    .toList()
                            + "; builds="
                            + buildRuns.recent(tenant, config.id(), 5).stream()
                                    .map(build -> build.buildNo() + ":" + build.status() + ":" + build.failureReason())
                                    .toList());

            List<PipelineStageRun> aggregates = store.stages(tenant.value(), runId).stream()
                    .filter(candidate -> candidate.rowRole() == PipelineStageRowRole.AGGREGATE)
                    .toList();
            assertTrue(
                    aggregates.stream()
                            .anyMatch(aggregate -> aggregate.execution().currentAttempt() >= 2),
                    "the stage never ran a second attempt: "
                            + aggregates.stream()
                                    .map(aggregate ->
                                            String.valueOf(aggregate.execution().currentAttempt()))
                                    .toList());

            runner.close();
        } finally {
            svn.close();
        }
    }

    /**
     * Starts the shipped runner entry point: it holds its own identity, keeps one outbound session open,
     * serves the build frames through {@link com.lightningpom.runner.SystemBuildDaemon}, and exposes the
     * artifact tree as a serve-only root - which is what lets the control plane pull the manifest after a
     * build, the half an in-process client cannot supply.
     */
    private RunnerHandle startRealRunner(TenantId tenant) throws Exception {
        Path data = Files.createDirectories(work.resolve("runner-data"));
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(data).loadOrGenerate();
        Instant now = Instant.now();
        String digest = "rr" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, tenant, "web-runner", "operator", now.plusSeconds(600), null));
        register.register(digest, identity.publicKey().toHex(), RunnerDaemon.RUNNER_VERSION, now)
                .orElseThrow();

        RunnerSettings settings = new RunnerSettings(
                URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + "/api/v1/agent/session"),
                "web-runner",
                data,
                Duration.ofSeconds(30),
                true,
                null);
        Thread thread =
                Thread.ofPlatform().name("runner-under-test").daemon().start(() -> new RunnerDaemon(settings).run());
        return new RunnerHandle(thread);
    }

    /**
     * A manual start picks the runner itself, so it is retried until the freshly connected agent is visible and
     * the build row is queued; the idempotency key keeps a retry from starting two runs.
     */
    private UUID startUntilQueued(Principal operator, TenantId tenant, UUID definitionId) {
        AtomicReference<UUID> runId = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(200))
                .alias("the build run is accepted")
                .until(() -> {
                    try {
                        PipelineStartResult started = PermissionContext.legacyEntry(
                                "contract.pipelineBuildRetry.start",
                                () -> runs.start(operator, tenant, definitionId, "retry-real-engine", Instant.now()));
                        runId.set(started.run().id());
                        return true;
                    } catch (RuntimeException _) {
                        return false;
                    }
                });
        return runId.get();
    }

    private record RunnerHandle(Thread thread) implements AutoCloseable {
        @Override
        public void close() {
            thread.interrupt();
            try {
                thread.join(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean commandAnswers(String... command) {
        try {
            Process process =
                    new ProcessBuilder(command).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException _) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** A real repository served by a real {@code svnserve} on loopback, seeded with one file at r1. */
    private static final class SvnServer implements AutoCloseable {

        private final Path repositories;
        private final Process server;
        private final int port;

        private SvnServer(Path repositories, Process server, int port) {
            this.repositories = repositories;
            this.server = server;
            this.port = port;
        }

        static SvnServer start(Path work) throws Exception {
            Path root = Files.createDirectories(work.resolve("svn"));
            Path repositories = Files.createDirectories(root.resolve("repositories"));
            Path repository = repositories.resolve("acme");
            run(root, "svnadmin", "create", repository.toString());
            Files.writeString(repository.resolve("conf/svnserve.conf"), """
                    [general]
                    anon-access = write
                    auth-access = write
                    realm = lightningpom-retry-real
                    """);

            int port = freePort();
            Process server = new ProcessBuilder(
                            "svnserve",
                            "-d",
                            "--foreground",
                            "--listen-host",
                            "127.0.0.1",
                            "--listen-port",
                            Integer.toString(port),
                            "-r",
                            repositories.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(root.resolve("svnserve.log").toFile())
                    .start();
            awaitServer(port);

            Path seed = Files.createDirectories(root.resolve("seed"));
            Files.writeString(seed.resolve("hello.txt"), "real subversion\n");
            // Seed through the local repository URL: svnserve's own import-over-commit path closes the
            // connection on some client builds, and the checkout the build engine performs still goes over
            // svnserve through the proxy under test.
            run(
                    root,
                    "svn",
                    "import",
                    "--non-interactive",
                    seed.toString(),
                    repository.toUri().toString(),
                    "-m",
                    "initial");
            return new SvnServer(repositories, server, port);
        }

        int port() {
            return port;
        }

        @Override
        public void close() {
            server.destroy();
            try {
                if (!server.waitFor(10, TimeUnit.SECONDS)) {
                    server.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                server.destroyForcibly();
            }
        }

        private static void awaitServer(int port) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < deadline) {
                try (Socket ignored = new Socket("127.0.0.1", port)) {
                    return;
                } catch (IOException _) {
                    Thread.sleep(100);
                }
            }
            throw new IllegalStateException("svnserve did not accept a connection on " + port);
        }
    }

    /**
     * A loopback TCP front for the real {@code svnserve} that breaks the <em>first</em> checkout mid-answer and
     * then serves every later connection normally.
     *
     * <p>Cutting only the first connection is what makes the case a retry case rather than an outage: the
     * executor's second attempt has to reach a whole engine, which is exactly what an operator gets after a
     * transient failure clears.
     */
    private static final class OneShotSeveringProxy implements AutoCloseable {

        private final ServerSocket server;
        private final InetSocketAddress target;
        private final List<Socket> accepted = new CopyOnWriteArrayList<>();
        private final AtomicBoolean cutOnce = new AtomicBoolean();
        private volatile boolean closed;

        private OneShotSeveringProxy(ServerSocket server, InetSocketAddress target) {
            this.server = server;
            this.target = target;
            Thread.ofVirtual().name("retry-proxy-accept-", 0).start(this::acceptLoop);
        }

        static OneShotSeveringProxy fronting(int port) throws IOException {
            ServerSocket server = new ServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            return new OneShotSeveringProxy(server, new InetSocketAddress("127.0.0.1", port));
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() {
            closed = true;
            for (Socket socket : accepted) {
                closeQuietly(socket);
            }
            closeQuietly(server);
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket socket = server.accept();
                    if (closed) {
                        closeQuietly(socket);
                        return;
                    }
                    accepted.add(socket);
                    Thread.ofVirtual().name("retry-proxy-pump-", 0).start(() -> pump(socket));
                } catch (IOException _) {
                    return;
                }
            }
        }

        private void pump(Socket front) {
            try (front;
                    Socket back = new Socket()) {
                back.connect(target);
                InputStream frontIn = front.getInputStream();
                OutputStream frontOut = front.getOutputStream();
                InputStream backIn = back.getInputStream();
                OutputStream backOut = back.getOutputStream();
                Thread upstream = Thread.ofVirtual().name("retry-proxy-up-", 0).start(() -> copy(frontIn, backOut));
                copy(backIn, frontOut, front);
                upstream.join(Duration.ofSeconds(2));
            } catch (IOException | InterruptedException _) {
                closeQuietly(front);
            }
        }

        /**
         * Copies the engine's answer, and on the first chunk of the first connection only, closes the client
         * socket: the checkout is left holding a half-delivered response, which is the fault under test.
         */
        private void copy(InputStream in, OutputStream out, Socket front) {
            byte[] buffer = new byte[8_192];
            try {
                boolean first = true;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (first && cutOnce.compareAndSet(false, true)) {
                        first = false;
                        closeQuietly(front);
                    }
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException _) {
                // The cable was cut or the peer closed; the copy ends, which is the point.
            }
        }

        private static void copy(InputStream in, OutputStream out) {
            byte[] buffer = new byte[8_192];
            try {
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException _) {
                // Closed from the other side.
            }
        }

        private static void closeQuietly(AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception _) {
                // Already closed, or just cut.
            }
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void run(Path directory, String... command) throws Exception {
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), command[0] + " did not finish");
        assertEquals(0, process.exitValue(), command[0] + " failed: " + output);
    }

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;
        static final ConfigurableApplicationContext pipelineContext;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "access-gateway", "identity-access", "system-config", "asset-operations", "pipeline-build");
                cluster.start("access-gateway", AccessGatewayApplication.class);
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=cluster-owner",
                        "--lightningpom.security.bootstrap-admin-password=cluster-secret-1");
                cluster.start("system-config", SystemConfigApplication.class);
                cluster.start("asset-operations", AssetOperationsApplication.class);
                cluster.start(
                        "pipeline-build",
                        PipelineBuildApplication.class,
                        "--lightningpom.pipeline.orchestration.enabled=true",
                        "--lightningpom.pipeline.dag.enabled=true",
                        "--lightningpom.pipeline.graph-editor.enabled=true");
            } catch (Exception failure) {
                throw new IllegalStateException("the retry real-engine contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            pipelineContext = cluster.context("pipeline-build");
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(cluster::close, "retry-real-engine-contract-cluster-shutdown"));
        }
    }
}
