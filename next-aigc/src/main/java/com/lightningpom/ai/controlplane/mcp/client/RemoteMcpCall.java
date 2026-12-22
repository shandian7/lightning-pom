package com.lightningpom.ai.controlplane.mcp.client;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** A cancellable in-flight JSON-RPC request. cancel()/close() are idempotent. */
public final class RemoteMcpCall implements AutoCloseable {

    private final long id;
    private final String method;
    private final Map<String, Object> params;
    private final Instant startedAt;
    private final AtomicBoolean completed = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicReference<McpHttpTransport.ActiveCall> active = new AtomicReference<>();
    private volatile Thread worker;
    private volatile Runnable cancellationNotifier;

    RemoteMcpCall(long id, String method, Map<String, Object> params, Clock clock) {
        this.id = id;
        this.method = method;
        this.params = Map.copyOf(params);
        this.startedAt = clock.instant();
    }

    public long id() {
        return id;
    }

    public Object jsonRpcId() {
        return id;
    }

    public String method() {
        return method;
    }

    public Map<String, Object> params() {
        return params;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public boolean completed() {
        return completed.get();
    }

    public boolean cancelled() {
        return cancelled.get();
    }

    void attach(Thread thread) {
        this.worker = thread;
    }

    void attach(McpHttpTransport.ActiveCall value) {
        active.set(value);
        if (cancelled.get()) {
            value.cancelAndClose();
        }
    }

    void finish() {
        if (completed.compareAndSet(false, true)) {
            McpHttpTransport.ActiveCall current = active.getAndSet(null);
            if (current != null) {
                current.closeStreamsQuietly();
            }
        }
    }

    void onCancelNotify(Runnable notifier) {
        cancellationNotifier = notifier;
        if (cancelled.get()) {
            notifier.run();
        }
    }

    /** First call cancels the HTTP stream and asks the server to stop; later calls are no-ops. */
    public boolean cancel() {
        if (completed.get() || !cancelled.compareAndSet(false, true)) {
            return false;
        }
        McpHttpTransport.ActiveCall current = active.getAndSet(null);
        if (current != null) {
            current.cancelAndClose();
        }
        Thread currentWorker = worker;
        if (currentWorker != null) {
            currentWorker.interrupt();
        }
        Runnable notifier = cancellationNotifier;
        if (notifier != null) {
            notifier.run();
        }
        return true;
    }

    @Override
    public void close() {
        cancel();
    }
}
