package com.lightningpom.gateway.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.SessionRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The session registry's read side, as the identity service answers it over its internal door.
 *
 * <p>The gateway is the edge every browser request crosses, so it has to apply the same eviction rule identity
 * applies: a digest whose registry row is gone is not a signed-in session, even though the shared session row
 * still deserializes. The check travels rather than being re-derived here, because the rows are identity's and
 * revocation has one definition.
 *
 * <p>Only the two reads the request path needs are implemented; ending or moving a session is identity's act and
 * refuses loudly rather than pretending to have done nothing.
 */
public final class RemoteSessionRegistry implements SessionRegistry {

    private static final String SERVICE = "identity-access";

    private final RestClient http;

    public RemoteSessionRegistry(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public boolean isLive(String digest) {
        try {
            Flag answer = http.post()
                    .uri("/internal/identity/session/is-live")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new DigestRequest(digest))
                    .retrieve()
                    .body(Flag.class);
            return answer != null && answer.value();
        } catch (RuntimeException refused) {
            // Fail closed: a registry that cannot be asked is not a registry that says yes.
            throw new IllegalStateException(
                    "the " + SERVICE + " service could not answer session liveness: " + refused.getMessage(), refused);
        }
    }

    @Override
    public void touch(String digest, Instant now) {
        try {
            http.post()
                    .uri("/internal/identity/session/touch")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new TouchRequest(digest, now.toEpochMilli()))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException refused) {
            throw new IllegalStateException(
                    "the " + SERVICE + " service could not record session activity: " + refused.getMessage(), refused);
        }
    }

    @Override
    public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {
        throw readOnly();
    }

    @Override
    public void move(String digest, TenantId tenant, Instant now) {
        throw readOnly();
    }

    @Override
    public void remove(String digest) {
        throw readOnly();
    }

    @Override
    public int removeInTenant(UUID sessionId, TenantId tenant) {
        throw readOnly();
    }

    @Override
    public int revokeAll(UUID userId) {
        throw readOnly();
    }

    @Override
    public int revokeAllExcept(UUID userId, String digest) {
        throw readOnly();
    }

    @Override
    public int revokeInTenant(UUID userId, TenantId tenant) {
        throw readOnly();
    }

    @Override
    public int revokeTenant(TenantId tenant) {
        throw readOnly();
    }

    @Override
    public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
        throw readOnly();
    }

    @Override
    public int deleteStale(Instant before) {
        throw readOnly();
    }

    private static UnsupportedOperationException readOnly() {
        return new UnsupportedOperationException(
                "the access gateway only reads session liveness and records activity; session writes belong to"
                        + " identity-access");
    }

    public record DigestRequest(String digest) {}

    public record TouchRequest(String digest, long nowEpochMillis) {}

    public record Flag(boolean value) {}
}
