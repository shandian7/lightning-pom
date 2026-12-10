package com.lightningpom.controlplane.mcp;

import com.lightningpom.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.controlplane.mcp.client.McpTransportException;
import com.lightningpom.controlplane.mcp.client.RemoteMcpClient;
import com.lightningpom.controlplane.mcp.client.RemoteMcpEndpoint;
import com.lightningpom.core.mcp.McpServer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

/** Tenant-scoped cached MCP clients. Retired instances close after their last lease. */
@Component
public final class McpClientProvider implements AutoCloseable {

    private final ConcurrentHashMap<Key, Holder> clients = new ConcurrentHashMap<>();
    private final McpClientProperties properties;
    private final McpServerService secrets;
    private final Clock clock;

    public McpClientProvider(McpClientProperties properties, McpServerService secrets, Clock clock) {
        this.properties = properties;
        this.secrets = secrets;
        this.clock = clock;
    }

    public Lease acquire(com.lightningpom.core.security.Principal caller, McpServer server) {
        Key key = new Key(server.tenant(), server.id());
        Holder holder = clients.compute(key, (ignored, current) -> {
            if (current != null && !current.retired.get()) {
                current.references.incrementAndGet();
                current.lastUsed = clock.instant();
                return current;
            }
            Map<String, String> headers = parseHeaders(caller, server);
            RemoteMcpEndpoint endpoint =
                    new RemoteMcpEndpoint(server.url(), headers, Duration.ofMillis(server.requestTimeoutMillis()));
            RemoteMcpClient client = new RemoteMcpClient(endpoint, properties, clock);
            try {
                client.initialize();
            } catch (McpTransportException failure) {
                client.close();
                throw failure;
            }
            return new Holder(client, clock);
        });
        return new Lease(key, holder);
    }

    private Map<String, String> parseHeaders(com.lightningpom.core.security.Principal caller, McpServer server) {
        if (server.headersSecret() == null) {
            return Map.of();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> raw = McpJson.read(secrets.openHeaders(caller, server), Map.class);
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            raw.forEach((name, value) -> headers.put(name, String.valueOf(value)));
            return headers;
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("stored MCP headers are invalid", failure);
        }
    }

    public void retire(McpServer server) {
        Key key = new Key(server.tenant(), server.id());
        Holder holder = clients.remove(key);
        if (holder != null) {
            holder.retire();
        }
    }

    public void retireAll() {
        clients.keySet().forEach(key -> {
            Holder holder = clients.remove(key);
            if (holder != null) {
                holder.retire();
            }
        });
    }

    @Override
    public void close() {
        retireAll();
    }

    public record Key(com.lightningpom.core.TenantId tenant, java.util.UUID serverId) {}

    private static final class Holder {
        private final RemoteMcpClient client;
        private final AtomicInteger references = new AtomicInteger(1);
        private final AtomicBoolean retired = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile Instant lastUsed;

        private Holder(RemoteMcpClient client, Clock clock) {
            this.client = client;
            this.lastUsed = clock.instant();
        }

        void retire() {
            retired.set(true);
            closeIfUnused();
        }

        void release() {
            int remaining = references.decrementAndGet();
            if (remaining < 0) {
                throw new IllegalStateException("MCP lease released twice");
            }
            if (remaining == 0 && retired.get()) {
                close();
            }
        }

        void closeIfUnused() {
            if (references.get() == 0) {
                close();
            }
        }

        void close() {
            if (closed.compareAndSet(false, true)) {
                client.close();
            }
        }
    }

    public final class Lease implements AutoCloseable {
        private final Key key;
        private final Holder holder;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(Key key, Holder holder) {
            this.key = key;
            this.holder = holder;
        }

        public RemoteMcpClient client() {
            return holder.client;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                holder.release();
            }
        }
    }
}
