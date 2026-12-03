package com.lightningpom.agent.session;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.FrameCodec;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/**
 * A command whose process cannot even start produces no result frame — the control plane's deadline
 * covers that gap — but this machine must not swallow the fact silently: the log line naming the
 * command id is the only trace an operator has. {@code System.getLogger} is routed through
 * {@code java.util.logging} here, so the capture is the same line an operator would grep.
 */
class AgentSessionCommandLogTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(5);
    private static final String LOGGER_NAME = "lightningpom.agent.session";

    @Test
    void aCommandThatDiesBeforeAResultIsSentStillNamesItselfInThisMachineLog() throws Exception {
        Logger logger = Logger.getLogger(LOGGER_NAME);
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        try {
            try (LoopbackWebSocket server = new LoopbackWebSocket();
                    var dial = Executors.newVirtualThreadPerTaskExecutor()) {
                var pair = Ed25519.generate();
                try (AgentSessionClient client = new AgentSessionClient(
                        server.endpoint(), "wire-3", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {
                    Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                    Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                    try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                        conn.sendText(
                                CODEC.encode(
                                        ProtocolVersion.CURRENT,
                                        MsgType.HELLO_ACK,
                                        1,
                                        Instant.now(),
                                        new HelloAck(ProtocolVersion.CURRENT, "s-3", "cred-1", 1_000)),
                                true);
                        assertEquals("s-3", opening.get(5, TimeUnit.SECONDS).sessionId());

                        conn.sendText(
                                CODEC.encode(
                                        ProtocolVersion.CURRENT,
                                        MsgType.COMMAND_DISPATCH_V2,
                                        2,
                                        Instant.now(),
                                        new CommandExecutionSpec(
                                                "cmd-late-9",
                                                List.of("no-such-binary-for-t128"),
                                                null,
                                                null,
                                                5_000,
                                                Map.of(),
                                                List.of(),
                                                null)),
                                true);

                        await().atMost(Duration.ofSeconds(5))
                                .until(() -> records.stream()
                                        .anyMatch(record -> record.getMessage().contains("cmd-late-9")));
                        LogRecord failure = records.stream()
                                .filter(record -> record.getMessage().contains("cmd-late-9"))
                                .findFirst()
                                .orElseThrow(() -> new AssertionError("no log line named cmd-late-9"));
                        assertEquals(
                                Level.WARNING,
                                failure.getLevel(),
                                "a command that died before its result is a warning, not silence");
                        assertTrue(
                                failure.getMessage().contains("CommandExecutionException"),
                                "the failure's own type is named: " + failure.getMessage());
                    }
                }
            }
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(null);
        }
    }
}
