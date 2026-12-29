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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.ai.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.ai.controlplane.mcp.client.McpTransportException;
import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpClient;
import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpEndpoint;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.mcp.McpServer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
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
    private final McpClientMetrics metrics;
    private final Clock clock;

    public McpClientProvider(
            McpClientProperties properties, McpServerService secrets, McpClientMetrics metrics, Clock clock) {
        this.properties = properties;
        this.secrets = secrets;
        this.metrics = metrics;
        this.clock = clock;
    }

    // PMD.CloseResource: the new client is either closed on initialize failure below or handed to a Holder
    // that closes it when its last lease ends or when another thread won the cache slot.
    @SuppressWarnings("PMD.CloseResource")
    public Lease acquire(com.lightningpom.core.security.Principal caller, McpServer server) {
        Key key = new Key(server.tenant(), server.id());
        Holder cached = clients.computeIfPresent(key, (ignored, current) -> {
            if (!current.retired.get()) {
                current.references.incrementAndGet();
                current.lastUsed = clock.instant();
                return current;
            }
            return null;
        });
        if (cached != null) {
            metrics.active(activeLeases());
            return new Lease(cached);
        }
        ensureCapacity(server.tenant());
        Map<String, String> headers = parseHeaders(caller, server);
        RemoteMcpEndpoint endpoint =
                new RemoteMcpEndpoint(server.url(), headers, Duration.ofMillis(server.requestTimeoutMillis()));
        RemoteMcpClient client = new RemoteMcpClient(endpoint, properties, clock);
        long started = System.nanoTime();
        try {
            client.initialize();
        } catch (McpTransportException failure) {
            client.close();
            metrics.clientRequest(server.id(), false, elapsed(started));
            throw failure;
        }
        metrics.clientRequest(server.id(), true, elapsed(started));
        Holder fresh = new Holder(client, clock);
        Holder raced = clients.putIfAbsent(key, fresh);
        if (raced != null) {
            // A concurrent run won the slot; drop ours so exactly one holder per server survives.
            fresh.retire();
            fresh.release();
            raced.references.incrementAndGet();
            raced.lastUsed = clock.instant();
            fresh = raced;
        }
        metrics.active(activeLeases());
        metrics.cached(clients.size());
        return new Lease(fresh);
    }

    /**
     * Keep the per-tenant cache under its configured ceiling. Only idle holders are evicted; when every
     * remaining holder still serves a run the acquisition fails with MCP_CACHE_LIMIT instead of evicting a
     * client mid-call.
     */
    private void ensureCapacity(TenantId tenant) {
        int limit = properties.maxCachedServersPerTenant();
        if (limit <= 0) {
            return;
        }
        List<Map.Entry<Key, Holder>> live = clients.entrySet().stream()
                .filter(entry -> entry.getKey().tenant().equals(tenant)
                        && !entry.getValue().retired.get())
                .sorted(Comparator.comparing(entry -> entry.getValue().lastUsed))
                .toList();
        int overflow = live.size() + 1 - limit;
        for (int index = 0; index < overflow; index++) {
            Map.Entry<Key, Holder> victim = live.get(index);
            if (victim.getValue().references.get() > 0) {
                continue;
            }
            if (clients.remove(victim.getKey(), victim.getValue())) {
                victim.getValue().retire();
            }
        }
        long remaining = clients.entrySet().stream()
                .filter(entry -> entry.getKey().tenant().equals(tenant)
                        && !entry.getValue().retired.get())
                .count();
        metrics.cached(clients.size());
        if (remaining + 1 > limit) {
            throw new McpCacheLimitException(
                    "the MCP client cache holds " + remaining + " in-use servers for this tenant");
        }
    }

    private static Duration elapsed(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos);
    }

    private int activeLeases() {
        return clients.values().stream()
                .mapToInt(holder -> holder.references.get())
                .sum();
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
        metrics.cached(clients.size());
    }

    public void retireAll() {
        clients.keySet().forEach(key -> {
            Holder holder = clients.remove(key);
            if (holder != null) {
                holder.retire();
            }
        });
        metrics.cached(clients.size());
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
        private final Holder holder;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(Holder holder) {
            this.holder = holder;
        }

        public RemoteMcpClient client() {
            return holder.client;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                holder.release();
                metrics.active(activeLeases());
            }
        }
    }
}
