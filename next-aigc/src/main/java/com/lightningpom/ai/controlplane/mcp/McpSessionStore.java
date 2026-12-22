package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.core.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The MCP Streamable HTTP session. {@code initialize} mints one id; every later request must present it in the
 * {@code Mcp-Session-Id} header and the id is bound to the tenant and client that minted it.
 *
 * <p>The store is deliberately in-memory: a session is a short-lived transport handle, not a durable credential,
 * and the bearer token remains the authentication on every request. A clustered deployment would need a shared
 * store or sticky routing before it could promise the same id on another instance; the token path itself is
 * unchanged by that limitation.
 */
public final class McpSessionStore {

    public static final String HEADER = "Mcp-Session-Id";
    public static final Duration LIFETIME = Duration.ofMinutes(30);

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public String create(TenantId tenant, String clientId, Instant now) {
        purgeExpired(now);
        String id = UUID.randomUUID().toString();
        sessions.put(id, new Session(id, tenant, clientId, now.plus(LIFETIME)));
        return id;
    }

    public Optional<Session> find(String id, TenantId tenant, String clientId, Instant now) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        Session session = sessions.get(id);
        if (session == null) {
            return Optional.empty();
        }
        if (!session.expiresAt().isAfter(now)) {
            sessions.remove(id, session);
            return Optional.empty();
        }
        if (!session.tenant().equals(tenant) || !session.clientId().equals(clientId)) {
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void remove(String id) {
        if (id != null) {
            sessions.remove(id);
        }
    }

    public int size() {
        return sessions.size();
    }

    private void purgeExpired(Instant now) {
        sessions.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    public record Session(String id, TenantId tenant, String clientId, Instant expiresAt) {}
}
