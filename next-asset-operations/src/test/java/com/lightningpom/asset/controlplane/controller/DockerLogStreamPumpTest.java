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
package com.lightningpom.asset.controlplane.controller;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.protocol.DockerLogCloseReason;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The pump is where the session reader and the HTTP response meet: it has to serialize a short log stream into
 * NDJSON, end exactly once, close the handle on every path, and refuse to grow without bound when the client
 * stops reading. These tests run on both delivery paths, so the controller's new class is not coverage the
 * cluster path never sees.
 */
class DockerLogStreamPumpTest {

    private static final class Collector implements DockerLogStreamPump.Sink {
        private final List<String> lines = new CopyOnWriteArrayList<>();
        private final CountDownLatch completed = new CountDownLatch(1);
        private final AtomicReference<Throwable> failed = new AtomicReference<>();
        private final AtomicBoolean refused = new AtomicBoolean();

        @Override
        public void write(byte[] line) throws IOException {
            if (refused.get()) {
                throw new IOException("the client went away");
            }
            lines.add(new String(line, StandardCharsets.UTF_8));
        }

        @Override
        public void complete() {
            completed.countDown();
        }

        @Override
        public void failed(Throwable cause) {
            failed.set(cause);
            completed.countDown();
        }

        void awaitTerminal() {
            await().atMost(Duration.ofSeconds(5)).until(() -> completed.getCount() == 0);
        }
    }

    private static DockerLogStream fakeStream(AtomicBoolean closed) {
        return new DockerLogStream() {
            @Override
            public void close() {
                closed.set(true);
            }
        };
    }

    @Test
    void chunksAndACloseBecomeTheNdjsonTheClientReads() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.chunk("first");
        pump.chunk("second");
        pump.closed(DockerLogCloseReason.COMPLETED);

        sink.awaitTerminal();
        assertEquals(
                List.of("{\"text\":\"first\"}\n", "{\"text\":\"second\"}\n", "{\"closed\":\"COMPLETED\"}\n"),
                sink.lines);
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
    }

    @Test
    void aGatewayFailureEndsTheStreamWithThePlatformsReason() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.failed("TIMED_OUT");

        sink.awaitTerminal();
        assertEquals(List.of("{\"failed\":\"TIMED_OUT\"}\n"), sink.lines);
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
    }

    /**
     * The queue bound only guards the machine side; the drain's write had none, so a client that connected
     * and then read nothing parked the drain's send inside the servlet buffer past any queue bound - the
     * stream wedged until TCP gave up. The write deadline ends that: the drain fails the response with the
     * sentence, and the machine's handle is closed without waiting for TCP to notice.
     */
    @Test
    void aWriteThatNeverCompletesFailsTheStreamAndClosesTheHandle() throws Exception {
        AtomicBoolean closed = new AtomicBoolean();
        CountDownLatch firstWriteArrived = new CountDownLatch(1);
        DockerLogStreamPump pump = new DockerLogStreamPump(4, 200);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Throwable> failed = new AtomicReference<>();

        pump.attach(fakeStream(closed));
        pump.start(new DockerLogStreamPump.Sink() {
            @Override
            public void write(byte[] line) {
                firstWriteArrived.countDown();
                try {
                    // The client that never reads: this write parks longer than the deadline, the way a
                    // full servlet buffer parks the emitter's send.
                    new CountDownLatch(1).await();
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override
            public void complete() {
                completed.countDown();
            }

            @Override
            public void failed(Throwable cause) {
                failed.set(cause);
                completed.countDown();
            }
        });

        pump.chunk("one");
        assertTrue(firstWriteArrived.await(5, TimeUnit.SECONDS), "the drain never wrote");

        assertTrue(completed.await(5, TimeUnit.SECONDS), "the wedged write never ended the stream");
        assertTrue(
                String.valueOf(failed.get()).contains("stopped reading"),
                "the failure names the client that stopped reading: " + failed.get());
        await().atMost(Duration.ofSeconds(5)).untilTrue(closed);
        // The pump is over either way: a chunk after the wedge is dropped, not queued for a stream that died.
        pump.chunk("two");
        assertEquals(0, completed.getCount(), "the stream ends exactly once");
    }

    @Test
    void aSlowConsumerEndsWithTheExplicitSentenceNotSilence() {
        DockerLogStreamPump pump = new DockerLogStreamPump(1);
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.chunk("kept");
        pump.chunk("over the bound");
        sink.awaitTerminal();

        assertEquals(List.of("{\"text\":\"kept\"}\n", "{\"failed\":\"SLOW_CONSUMER\"}\n"), sink.lines);
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
    }

    @Test
    void aSecondChunkAfterTheTerminalIsIgnored() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.chunk("before");
        pump.closed(DockerLogCloseReason.CANCELLED);
        pump.chunk("after");
        pump.failed("late");

        sink.awaitTerminal();
        assertEquals(List.of("{\"text\":\"before\"}\n", "{\"closed\":\"CANCELLED\"}\n"), sink.lines);
    }

    @Test
    void cancellingTheHttpSideWakesTheDrainThreadAndClosesTheHandle() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.cancel();
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
        assertTrue(sink.lines.isEmpty());
    }

    @Test
    void aWriteFailureStillClosesTheHandle() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        sink.refused.set(true);
        pump.start(sink);
        pump.chunk("cannot be written");

        await().atMost(Duration.ofSeconds(5)).until(() -> sink.failed.get() != null);
        await().atMost(Duration.ofSeconds(5)).until(closed::get);
    }

    @Test
    void anEmptyOrNullChunkIsNotPutOnTheWire() {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean closed = new AtomicBoolean();
        pump.attach(fakeStream(closed));
        Collector sink = new Collector();
        pump.start(sink);

        pump.chunk(null);
        pump.chunk("");
        pump.closed(DockerLogCloseReason.COMPLETED);

        sink.awaitTerminal();
        assertEquals(List.of("{\"closed\":\"COMPLETED\"}\n"), sink.lines);
    }

    @Test
    void thePumpIsStartedOnceAndItsCapacityIsPositive() {
        assertThrows(IllegalArgumentException.class, () -> new DockerLogStreamPump(0));
        DockerLogStreamPump pump = new DockerLogStreamPump();
        AtomicBoolean firstClosed = new AtomicBoolean();
        AtomicBoolean secondClosed = new AtomicBoolean();
        pump.attach(fakeStream(firstClosed));
        pump.attach(fakeStream(secondClosed));
        assertTrue(secondClosed.get(), "attaching a second handle must close the duplicate");
        Collector sink = new Collector();
        pump.start(sink);
        assertThrows(IllegalStateException.class, () -> pump.start(new Collector()));
        pump.cancel();
        await().atMost(Duration.ofSeconds(5)).until(firstClosed::get);
        assertFalse(sink.refused.get());
    }
}
