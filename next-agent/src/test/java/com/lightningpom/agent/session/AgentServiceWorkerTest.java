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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceHealth;
import com.lightningpom.protocol.ServiceLogAction;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import com.lightningpom.protocol.ServiceRuntimeReport;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.net.ServerSocket;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentServiceWorkerTest {

    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String AGENT = UUID.randomUUID().toString();
    private static final FrameCodec CODEC = new FrameCodec();

    @TempDir
    Path temp;

    /** The identity the guard read before this class pinned it, put back when the case ends. */
    private String buildMachineUser;

    /**
     * The launch witnesses need an agent that will start services, and the guard's whole input is the
     * {@code user.name} property. A build container runs as root - Gitee Go's maven image does, which is why
     * every launch here once came back with a launch count of zero and a "condition not met" instead of a
     * service - so inheriting the machine's identity made ten of these thirteen cases a witness about the
     * build machine rather than about the supervisor. The input is pinned instead of the cases being
     * skipped: what they assert (argv fidelity, the working directory, output and log capture, exit codes,
     * backoff, the crash window) is the same whoever runs them, and the refusal of a root agent is
     * witnessed by {@link #aRootAgentRefusesToLaunchServices} against this same property.
     */
    @BeforeEach
    void poseAsAnAgentThatMayLaunchServices() {
        buildMachineUser = System.getProperty("user.name");
        System.setProperty("user.name", "lightningpom-service-witness");
    }

    @AfterEach
    void restoreTheBuildMachineUser() {
        if (buildMachineUser == null) {
            System.clearProperty("user.name");
        } else {
            System.setProperty("user.name", buildMachineUser);
        }
    }

    @Test
    void aDefinitionIsAcknowledgedAndAStaleVersionIsRefused() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(new AgentFrameSender(() -> transport, () -> true));

        worker.definition(upsert("r1", 2, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER));
        worker.definition(upsert("r2", 1, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER));

        List<DecodedFrame> frames = transport.frames();
        assertEquals(MsgType.SERVICE_DEFINITION_ACK, frames.get(0).type());
        ServiceDefinitionAck accepted = CODEC.body(frames.get(0), ServiceDefinitionAck.class);
        assertTrue(accepted.accepted());
        ServiceDefinitionAck stale = CODEC.body(frames.get(1), ServiceDefinitionAck.class);
        assertFalse(stale.accepted());
        assertEquals("STALE_VERSION", stale.reason());
        worker.close();
    }

    @Test
    void startAndStopReportTheObservedState() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(new AgentFrameSender(() -> transport, () -> true));

        worker.definition(
                upsert("r1", 1, ServiceRunMode.FILE, "printf started > started; sleep 60", ServiceRestartPolicy.NEVER));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        Path marker = temp.resolve("started");
        await(() -> Files.exists(marker));
        assertTrue(Files.exists(marker), "the shell command ran in the working directory");

        worker.desired(new ServiceDesiredStateFrame("r3", SERVICE, ServiceAction.STOP));
        ServiceRuntimeReport running = reports(transport).stream()
                .filter(report -> report.actualState() == ServiceActualState.RUNNING)
                .findFirst()
                .orElseThrow();
        assertEquals(1, running.version());
        assertEquals(ServiceDesiredState.RUNNING, running.desiredState());
        worker.close();
    }

    @Test
    void aSnapshotForgetsWhatTheControlPlaneNoLongerOwnsAndRefusesTheOldVersion() {
        ServiceStateStore state = new ServiceStateStore(temp.resolve("snapshot-state"));
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                ServiceSupervision.DEFAULT,
                ServiceLogStore.disabled(),
                state);
        worker.definition(upsert("r1", 2, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER));
        assertEquals(1, state.load().definitions().size());

        worker.snapshot(new ServiceSnapshotFrame(List.of()));

        assertEquals(0, state.load().definitions().size());
        assertTrue(state.load().tombstones().containsKey(SERVICE));

        worker.definition(upsert("r2", 1, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER));
        List<DecodedFrame> frames = transport.frames();
        ServiceDefinitionAck refused = CODEC.body(frames.getLast(), ServiceDefinitionAck.class);
        assertFalse(refused.accepted());
        assertEquals("TOMBSTONED", refused.reason());
        worker.close();
    }

    @Test
    void aRestartedWorkerRestoresAnAutoStartDefinitionWithoutAFrame() throws Exception {
        ServiceStateStore state = new ServiceStateStore(temp.resolve("restart-state"));
        RecordingWebSocket first = new RecordingWebSocket();
        AgentServiceWorker before = new AgentServiceWorker(
                new AgentFrameSender(() -> first, () -> true),
                ServiceSupervision.DEFAULT,
                ServiceLogStore.disabled(),
                state);
        before.definition(upsert(
                "r1", 1, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER, ServiceProbe.none(), true));
        before.close();

        RecordingWebSocket second = new RecordingWebSocket();
        AgentServiceWorker after = new AgentServiceWorker(
                new AgentFrameSender(() -> second, () -> true),
                ServiceSupervision.DEFAULT,
                ServiceLogStore.disabled(),
                state);
        await(() -> reports(second).stream().anyMatch(report -> report.actualState() == ServiceActualState.RUNNING));
        after.close();
    }

    @Test
    void aFailedProbeMarksARunningServiceUnhealthy() throws Exception {
        int unusedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            unusedPort = probe.getLocalPort();
        }
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                ServiceSupervision.DEFAULT,
                ServiceLogStore.disabled(),
                ServiceStateStore.disabled());
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "sleep 60",
                ServiceRestartPolicy.NEVER,
                ServiceProbe.tcp(unusedPort, 5, 1),
                true));

        await(() -> reports(transport).stream().anyMatch(report -> report.health() == ServiceHealth.UNHEALTHY));
        ServiceRuntimeReport unhealthy = reports(transport).stream()
                .filter(report -> report.health() == ServiceHealth.UNHEALTHY)
                .findFirst()
                .orElseThrow();
        assertNotNull(unhealthy.probeError());
        worker.close();
    }

    @Test
    void aFailedProbeRestartsAServiceThatAllowsRestart() throws Exception {
        // P2#16: the monitor now acts. ON_FAILURE covers a probe that crosses its failure threshold, and the
        // restart is counted in the supervised restart budget so the report shows it.
        int unusedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            unusedPort = probe.getLocalPort();
        }
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                ServiceSupervision.DEFAULT,
                ServiceLogStore.disabled(),
                ServiceStateStore.disabled());
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "sleep 60",
                ServiceRestartPolicy.ON_FAILURE,
                ServiceProbe.tcp(unusedPort, 5, 1),
                true));

        await(() -> reports(transport).stream().anyMatch(report -> report.restartCount() > 0));
        worker.close();
    }

    @Test
    void aJarServiceLaunchesItsMainClassWithJvmArgsAndArgs() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assumptions.assumeTrue(compiler != null, "a JDK compiler is needed to build the test main class");
        Path source = temp.resolve("Main.java");
        Files.writeString(source, """
                public class Main {
                    public static void main(String[] args) throws Exception {
                        java.nio.file.Path target = java.nio.file.Path.of(args[0]);
                        java.nio.file.Path partial = target.resolveSibling(target.getFileName() + ".part");
                        java.nio.file.Files.writeString(partial, System.getProperty("lightningpom.value", ""));
                        java.nio.file.Files.move(partial, target,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                        Thread.sleep(60000);
                    }
                }
                """);
        assertEquals(0, compiler.run(null, null, null, "-d", temp.toString(), source.toString()));
        Path marker = temp.resolve("jar-marker");

        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(new AgentFrameSender(() -> transport, () -> true));
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "jar",
                ServiceRunMode.JAR,
                "Main",
                "-Dlightningpom.value=hello",
                marker.toString(),
                null,
                null,
                temp.toString(),
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        worker.definition(new ServiceDefinitionFrame("r1", SERVICE, 1, false, definition));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));

        await(() -> Files.exists(marker));
        assertEquals("hello", Files.readString(marker), "mainClass ran with jvmArgs and args from the lib dir");
        ServiceRuntimeReport running = reports(transport).stream()
                .filter(report -> report.actualState() == ServiceActualState.RUNNING)
                .findFirst()
                .orElseThrow();
        assertNotNull(running.pid());
        worker.close();
    }

    @Test
    void outputLandsInTheLogStoreAndClearAnswersWithTheFileCount() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ServiceLogStore store = new ServiceLogStore(temp.resolve("service-logs"), 64L * 1024 * 1024);
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true), ServiceSupervision.DEFAULT, store);

        worker.definition(
                upsert("r1", 1, ServiceRunMode.FILE, "printf 'alpha\\nbeta\\n'; sleep 60", ServiceRestartPolicy.NEVER));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        await(() -> store.tail(SERVICE, 10).text().contains("beta"));

        worker.logRequest(new ServiceLogRequest("l1", SERVICE, ServiceLogAction.TAIL, 10));
        await(() -> logResults(transport).stream().anyMatch(result -> result.action() == ServiceLogAction.TAIL));
        ServiceLogResult tail = logResults(transport).stream()
                .filter(result -> result.action() == ServiceLogAction.TAIL)
                .findFirst()
                .orElseThrow();
        assertTrue(tail.accepted());
        assertTrue(tail.text().contains("alpha") && tail.text().contains("beta"), tail.text());
        assertFalse(tail.truncated());
        assertEquals(2, tail.lines());

        worker.logRequest(new ServiceLogRequest("l2", SERVICE, ServiceLogAction.CLEAR, 0));
        await(() -> logResults(transport).stream().anyMatch(result -> result.action() == ServiceLogAction.CLEAR));
        ServiceLogResult clear = logResults(transport).stream()
                .filter(result -> result.action() == ServiceLogAction.CLEAR)
                .findFirst()
                .orElseThrow();
        assertTrue(clear.accepted());
        assertTrue(clear.clearedFiles() >= 1, "the running service's file was cleared");

        worker.logRequest(new ServiceLogRequest("l3", SERVICE, ServiceLogAction.TAIL, 10));
        await(() -> logResults(transport).stream()
                .filter(result -> result.action() == ServiceLogAction.TAIL)
                .anyMatch(result -> result.text().isEmpty()));
        worker.close();
    }

    @Test
    void aScriptServiceRunsItsRenderedBody() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(new AgentFrameSender(() -> transport, () -> true));
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "script",
                ServiceRunMode.SCRIPT,
                null,
                null,
                null,
                "printf script > script-marker; sleep 60",
                SERVICE,
                temp.toString(),
                Map.of(),
                ServiceRestartPolicy.NEVER,
                false,
                1024,
                1,
                1);
        worker.definition(new ServiceDefinitionFrame("r1", SERVICE, 1, false, definition));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));

        Path marker = temp.resolve("script-marker");
        await(() -> Files.exists(marker));
        assertEquals("script", Files.readString(marker));
        worker.close();
    }

    @Test
    void aFailureRestartsAfterTheBackoffDelay() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                new ServiceSupervision(new long[] {150, 300}, 60_000, 100));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "printf 'x\\n' >> " + launches + "; exit 1",
                ServiceRestartPolicy.ON_FAILURE));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));

        List<Long> launchTimes = new ArrayList<>();
        int[] seen = {0};
        await(() -> {
            int count = countLines(launches);
            if (count > seen[0]) {
                launchTimes.add(System.nanoTime());
                seen[0] = count;
            }
            return count >= 2;
        });
        worker.close();
        long gapMillis = (launchTimes.get(1) - launchTimes.get(0)) / 1_000_000;
        assertTrue(gapMillis >= 100, "the second launch waited for the backoff rung, gap=" + gapMillis + "ms");
        assertTrue(reports(transport).stream().anyMatch(report -> report.restartCount() >= 1));
    }

    @Test
    void fiveCrashesInTheWindowStopTheServiceInFailed() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                new ServiceSupervision(new long[] {10, 10}, 60_000, 5));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "printf 'x\\n' >> " + launches + "; exit 1",
                ServiceRestartPolicy.ON_FAILURE));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));

        await(() -> reports(transport).stream().anyMatch(report -> report.actualState() == ServiceActualState.FAILED));
        Thread.sleep(150);
        assertEquals(5, countLines(launches), "five crashes launched five times and then stopped");
        ServiceRuntimeReport failed = reports(transport).stream()
                .filter(report -> report.actualState() == ServiceActualState.FAILED)
                .reduce((first, second) -> second)
                .orElseThrow();
        assertEquals(ServiceDesiredState.RUNNING, failed.desiredState(), "the operator still wants it running");
        assertEquals(5, failed.crashTimestamps().size());
        assertEquals(4, failed.restartCount());
        worker.close();
    }

    @Test
    void aManualRestartClearsTheCrashWindow() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                new ServiceSupervision(new long[] {10, 10}, 60_000, 5));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "printf 'x\\n' >> " + launches + "; exit 1",
                ServiceRestartPolicy.ON_FAILURE));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        await(() -> reports(transport).stream().anyMatch(report -> report.actualState() == ServiceActualState.FAILED));

        int before = reports(transport).size();
        worker.desired(new ServiceDesiredStateFrame("r3", SERVICE, ServiceAction.RESTART));
        await(() -> reports(transport).size() > before
                && reports(transport).stream()
                        .skip(before)
                        .anyMatch(report -> report.actualState() == ServiceActualState.RUNNING
                                && report.crashTimestamps().isEmpty()));
        ServiceRuntimeReport relaunched = reports(transport).stream()
                .skip(before)
                .filter(report -> report.actualState() == ServiceActualState.RUNNING)
                .findFirst()
                .orElseThrow();
        assertTrue(relaunched.crashTimestamps().isEmpty(), "the manual restart cleared the window");
        assertEquals(4, relaunched.restartCount(), "the cumulative restart count is not reset");
        worker.close();
    }

    @Test
    void stopCancelsAPendingRestart() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                new ServiceSupervision(new long[] {300}, 60_000, 100));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "printf 'x\\n' >> " + launches + "; exit 1",
                ServiceRestartPolicy.ON_FAILURE));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        await(() -> countLines(launches) >= 1);
        worker.desired(new ServiceDesiredStateFrame("r3", SERVICE, ServiceAction.STOP));
        Thread.sleep(500);
        assertEquals(1, countLines(launches), "a stopped service is not resurrected by its pending restart");
        worker.close();
    }

    @Test
    void alwaysRestartsACleanExitWithoutRecordingCrashes() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true),
                new ServiceSupervision(new long[] {30}, 60_000, 100));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1",
                1,
                ServiceRunMode.FILE,
                "printf 'x\\n' >> " + launches + "; exit 0",
                ServiceRestartPolicy.ALWAYS));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        await(() -> countLines(launches) >= 2);
        worker.close();
        assertTrue(
                reports(transport).stream()
                        .allMatch(report -> report.crashTimestamps().isEmpty()),
                "a clean exit under ALWAYS is a restart, not a crash");
        assertTrue(reports(transport).stream().anyMatch(report -> report.restartCount() >= 1));
    }

    @Test
    void neverDoesNotRestartAFailure() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        AgentServiceWorker worker = new AgentServiceWorker(
                new AgentFrameSender(() -> transport, () -> true), new ServiceSupervision(new long[] {10}, 60_000, 5));
        Path launches = temp.resolve("launches");
        worker.definition(upsert(
                "r1", 1, ServiceRunMode.FILE, "printf 'x\\n' >> " + launches + "; exit 1", ServiceRestartPolicy.NEVER));
        worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
        await(() -> reports(transport).stream().anyMatch(report -> report.actualState() == ServiceActualState.FAILED));
        Thread.sleep(100);
        assertEquals(1, countLines(launches));
        assertTrue(reports(transport).stream().noneMatch(report -> report.restartCount() > 0));
        worker.close();
    }

    @Test
    void aRootAgentRefusesToLaunchServices() throws Exception {
        Assumptions.assumeTrue(
                !System.getProperty("os.name", "").toLowerCase().contains("windows"), "the root guard is POSIX-only");
        String original = System.getProperty("user.name");
        System.setProperty("user.name", "root");
        try {
            RecordingWebSocket transport = new RecordingWebSocket();
            AgentServiceWorker worker = new AgentServiceWorker(new AgentFrameSender(() -> transport, () -> true));
            worker.definition(upsert("r1", 1, ServiceRunMode.FILE, "sleep 60", ServiceRestartPolicy.NEVER));
            worker.desired(new ServiceDesiredStateFrame("r2", SERVICE, ServiceAction.START));
            ServiceRuntimeReport failed = reports(transport).stream()
                    .filter(report -> report.actualState() == ServiceActualState.FAILED)
                    .findFirst()
                    .orElseThrow();
            assertTrue(failed.lastError().contains("root"), failed.lastError());
            worker.close();
        } finally {
            if (original == null) {
                System.clearProperty("user.name");
            } else {
                System.setProperty("user.name", original);
            }
        }
    }

    @Test
    void theProductionSupervisionIsThePinnedLadderAndWindow() {
        ServiceSupervision production = ServiceSupervision.DEFAULT;
        assertArrayEqualsLong(new long[] {1_000, 5_000, 30_000, 120_000, 600_000}, production.backoffMillis());
        assertEquals(600_000, production.crashWindowMillis());
        assertEquals(5, production.crashThreshold());
    }

    private static void assertArrayEqualsLong(long[] expected, long[] actual) {
        assertEquals(expected.length, actual.length);
        for (int index = 0; index < expected.length; index++) {
            assertEquals(expected[index], actual[index], "rung " + index);
        }
    }

    private ServiceDefinitionFrame upsert(
            String requestId, long version, ServiceRunMode mode, String command, ServiceRestartPolicy policy) {
        return upsert(requestId, version, mode, command, policy, ServiceProbe.none(), false);
    }

    private ServiceDefinitionFrame upsert(
            String requestId,
            long version,
            ServiceRunMode mode,
            String command,
            ServiceRestartPolicy policy,
            ServiceProbe probe,
            boolean autoStart) {
        ServiceDefinitionPayload definition = new ServiceDefinitionPayload(
                SERVICE,
                AGENT,
                "worker",
                mode,
                mode == ServiceRunMode.JAR ? "Main" : null,
                null,
                null,
                command,
                mode == ServiceRunMode.SCRIPT ? SERVICE : null,
                temp.toString(),
                Map.of("TOKEN", "secret"),
                policy,
                autoStart,
                1024,
                1,
                version,
                probe);
        return new ServiceDefinitionFrame(requestId, SERVICE, version, false, definition);
    }

    private static List<ServiceLogResult> logResults(RecordingWebSocket transport) {
        return transport.frames().stream()
                .filter(frame -> frame.type() == MsgType.SERVICE_LOG_RESULT)
                .map(frame -> CODEC.body(frame, ServiceLogResult.class))
                .toList();
    }

    private static List<ServiceRuntimeReport> reports(RecordingWebSocket transport) {
        return transport.frames().stream()
                .filter(frame -> frame.type() == MsgType.SERVICE_RUNTIME)
                .map(frame -> CODEC.body(frame, ServiceRuntimeReport.class))
                .toList();
    }

    private static int countLines(Path file) {
        try {
            if (!Files.exists(file)) {
                return 0;
            }
            return (int) Files.readAllLines(file).stream()
                    .filter(line -> !line.isBlank())
                    .count();
        } catch (Exception failure) {
            return 0;
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int index = 0; index < 500 && !condition.getAsBoolean(); index++) {
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean(), "condition not met within the wait budget");
    }

    private static final class RecordingWebSocket implements WebSocket {

        private final List<String> texts = new ArrayList<>();

        synchronized List<DecodedFrame> frames() {
            return texts.stream().map(CODEC::decode).toList();
        }

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            synchronized (this) {
                texts.add(data.toString());
            }
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void abort() {}

        @Override
        public void request(long n) {}

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }

        @Override
        public boolean isOutputClosed() {
            return false;
        }

        @Override
        public String getSubprotocol() {
            return "";
        }
    }
}
