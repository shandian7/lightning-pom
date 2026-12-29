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

import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.protocol.DockerLogCloseReason;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * One open container log stream turned into the NDJSON lines a browser reads.
 *
 * <p>The gateway calls a listener on the session's own reader thread, so nothing here may wait for the HTTP
 * client. A bounded queue separates the two: the callbacks only offer an event and return, and a virtual
 * thread serializes the events into the response. The queue is deliberately bounded - a client that stops
 * reading must not become an unbounded buffer inside the control plane - and reaching the bound ends the
 * stream with an explicit {@code {"failed":"SLOW_CONSUMER"}} rather than dropping lines in silence. That
 * terminal is written after the chunks already queued, so a reader sees everything the platform accepted and
 * then the one sentence that says why the rest is not coming.
 *
 * <p>Exactly one terminal is accepted: a close and a failure that race each other, or a failure that races
 * the slow-consumer bound, leaves the first one as the stream's end. The stream handle is closed on every exit
 * path - the agent's own terminal, a slow consumer, a write failure, or the emitter completing because the
 * client went away - because a handle nobody closes keeps the machine following a stream nobody reads.
 *
 * <p>The reserved slots in the queue are what make the two guarantees compatible: chunk events may fill at
 * most {@link #chunkCapacity} entries, leaving room for one terminal and the stop marker used when the HTTP
 * side completes. A producer therefore never has to block to deliver the sentence that ends the stream.
 *
 * <p>The drain's write carries a deadline of its own, because the emitter's {@code -1} timeout is deliberate
 * silence and the slow-consumer bound only guards the queue: a client that connects and then never reads
 * parks the drain's {@code send} inside the servlet buffer, past any queue bound, until TCP gives up. Past
 * the write deadline the pump ends the response with the failure, releases the drain, and closes the
 * machine's handle - the write itself, if the send is still parked, finishes alone on its own thread once
 * the connection goes, holding nothing but that thread.
 */
public final class DockerLogStreamPump implements DockerLogListener {

    /** The code a client reads when this platform, not the engine, ended the stream because it fell behind. */
    public static final String SLOW_CONSUMER = "SLOW_CONSUMER";

    /** Sixty-four protocol chunks is at most about one megabyte of text waiting for a client to read it. */
    public static final int DEFAULT_CHUNK_CAPACITY = 64;

    /**
     * How long one line may take to reach the client before the pump decides nobody is reading. Longer than
     * any legitimate pause a reading client makes - a paused browser tab still drains the socket buffer -
     * and short enough that a wedged connection does not hold the stream for hours.
     */
    static final long DEFAULT_WRITE_TIMEOUT_MILLIS = 30_000;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What the queue carries: text, one of the two terminals, or the marker that ends a cancelled pump. */
    private record Event(Kind kind, String value) {}

    private enum Kind {
        TEXT,
        CLOSED,
        FAILED,
        STOP
    }

    private static final Event STOP = new Event(Kind.STOP, null);

    private final int chunkCapacity;
    private final long writeTimeoutMillis;
    private final BlockingQueue<Event> events;
    private final AtomicBoolean ended = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicReference<DockerLogStream> stream = new AtomicReference<>();

    public DockerLogStreamPump() {
        this(DEFAULT_CHUNK_CAPACITY, DEFAULT_WRITE_TIMEOUT_MILLIS);
    }

    /**
     * The capacity is the number of chunks a slow client may fall behind by before this pump ends the stream;
     * tests lower it so the bound is reached without writing a megabyte.
     */
    public DockerLogStreamPump(int chunkCapacity) {
        this(chunkCapacity, DEFAULT_WRITE_TIMEOUT_MILLIS);
    }

    /** The same, with the write deadline injectable for the same reason the capacity is. */
    public DockerLogStreamPump(int chunkCapacity, long writeTimeoutMillis) {
        if (chunkCapacity < 1) {
            throw new IllegalArgumentException("chunkCapacity must be at least 1, got " + chunkCapacity);
        }
        if (writeTimeoutMillis < 1) {
            throw new IllegalArgumentException("writeTimeoutMillis must be at least 1, got " + writeTimeoutMillis);
        }
        this.chunkCapacity = chunkCapacity;
        this.writeTimeoutMillis = writeTimeoutMillis;
        // Two extra slots: one terminal and one stop marker. Chunk producers stop at chunkCapacity, so a
        // terminal can always be delivered even when the queue is otherwise full.
        this.events = new ArrayBlockingQueue<>(chunkCapacity + 2);
    }

    /**
     * Takes the handle the use case returned. The handle is attached after {@code open} returns, but the
     * gateway may already have delivered a terminal on this thread; the pump therefore queues before the
     * handle exists and closes it here when the stream ended during that gap.
     */
    void attach(DockerLogStream opened) {
        Objects.requireNonNull(opened, "opened");
        if (!stream.compareAndSet(null, opened)) {
            opened.close();
            return;
        }
        if (ended.get() || cancelled.get()) {
            closeQuietly();
        }
    }

    /** Starts the one virtual thread that drains the queue; called once, after the response is ready. */
    void start(Sink sink) {
        Objects.requireNonNull(sink, "sink");
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("a log pump is started once");
        }
        Thread.ofVirtual().name("docker-log-stream").start(() -> drain(sink));
    }

    /** The HTTP side completed or failed; stop following, wake the drain thread, and release the waiter. */
    void cancel() {
        if (!cancelled.compareAndSet(false, true)) {
            return;
        }
        events.add(STOP);
        closeQuietly();
    }

    @Override
    public void chunk(String text) {
        // DockerLogChunk refuses null and empty text before it reaches a session; this listener keeps that
        // contract rather than putting an unrepresentable chunk in the queue.
        if (text == null || text.isEmpty()) {
            return;
        }
        synchronized (this) {
            if (ended.get()) {
                return;
            }
            if (events.size() >= chunkCapacity) {
                finish(new Event(Kind.FAILED, SLOW_CONSUMER), true);
                return;
            }
            events.add(new Event(Kind.TEXT, text));
        }
    }

    @Override
    public void closed(DockerLogCloseReason reason) {
        finish(new Event(Kind.CLOSED, Objects.requireNonNull(reason, "reason").name()), false);
    }

    @Override
    public void failed(String reason) {
        finish(new Event(Kind.FAILED, Objects.requireNonNull(reason, "reason")), false);
    }

    private synchronized void finish(Event terminal, boolean slowConsumer) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        events.add(terminal);
        if (slowConsumer) {
            // The drain thread may be stuck writing to the client that caused the overflow; closing the
            // handle here stops the machine's side independently of that write. The virtual thread keeps
            // the session's reader thread free, which is the whole reason this class exists.
            Thread.ofVirtual().name("docker-log-slow-consumer").start(this::closeQuietly);
        }
    }

    private void drain(Sink sink) {
        try {
            while (true) {
                Event event = events.take();
                switch (event.kind()) {
                    case STOP -> {
                        return;
                    }
                    case TEXT -> writeWithDeadline(sink, line(new TextLine(event.value())));
                    case CLOSED -> {
                        writeWithDeadline(sink, line(new ClosedLine(event.value())));
                        sink.complete();
                        return;
                    }
                    case FAILED -> {
                        writeWithDeadline(sink, line(new FailedLine(event.value())));
                        sink.complete();
                        return;
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(sink, interrupted);
        } catch (IOException disconnected) {
            fail(sink, disconnected);
        } catch (RuntimeException failure) {
            fail(sink, failure);
        } finally {
            closeQuietly();
        }
    }

    /** Ends the response on a failure, without letting the failure of that call escape the drain thread. */
    private static void fail(Sink sink, Throwable cause) {
        try {
            sink.failed(cause);
        } catch (RuntimeException bestEffortFailure) {
            // swallow: the emitter may already be complete; the handle still closes in the finally block, which is
            // the part the machine can observe.

            System.getLogger(DockerLogStreamPump.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * One line to the client, with the deadline above it. The send runs on its own thread so the deadline
     * can be a real one: a send parked inside a full servlet buffer is ended by the timeout from the drain's
     * side, which then fails the response and closes the machine's handle, while the parked send itself -
     * an unmounted virtual thread holding nothing but the socket - finishes whenever the connection goes.
     */
    private void writeWithDeadline(Sink sink, byte[] line) throws IOException {
        try {
            CompletableFuture.runAsync(() -> {
                        try {
                            sink.write(line);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .orTimeout(writeTimeoutMillis, TimeUnit.MILLISECONDS)
                    .join();
        } catch (CompletionException stalled) {
            Throwable cause = stalled.getCause();
            if (cause instanceof TimeoutException) {
                throw new IOException("a log stream write did not complete within " + writeTimeoutMillis
                        + " ms; the client stopped reading");
            }
            if (cause instanceof UncheckedIOException io) {
                throw io.getCause();
            }
            if (cause instanceof RuntimeException runtime) {
                Failures.rethrow(runtime);
                return;
            }
            throw stalled;
        }
    }

    /**
     * The bytes of one NDJSON record, newline included. UTF-8 is the encoding every JSON reader assumes for
     * this media type, and doing it here rather than in a message converter keeps a chunk's text from
     * depending on a converter's default charset.
     */
    private static byte[] line(Object event) {
        try {
            return (JSON.writeValueAsString(event) + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (JacksonException impossible) {
            // Three records of strings cannot fail to serialize; if they ever do, the stream must end rather
            // than continue with a record the client cannot parse.
            throw new IllegalStateException("a docker log event could not be encoded as JSON", impossible);
        }
    }

    private void closeQuietly() {
        try (DockerLogStream opened = stream.getAndSet(null)) {
            // getAndSet makes concurrent cancel/terminal paths close the handle once.
        } catch (RuntimeException bestEffortFailure) {
            // swallow: close() is documented never to throw; this only keeps a transport thread alive if an adapter
            // breaks that promise. There is no caller that could act on a second failure here.

            System.getLogger(DockerLogStreamPump.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** Where one record goes: the emitter in production, a collector in tests. */
    interface Sink {

        void write(byte[] line) throws IOException;

        void complete();

        void failed(Throwable cause);
    }

    private record TextLine(String text) {}

    private record ClosedLine(String closed) {}

    private record FailedLine(String failed) {}
}
