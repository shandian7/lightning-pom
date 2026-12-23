package com.lightningpom.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpTokenTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final CredentialKeyring KEYRING =
            new CredentialKeyring(Map.of(1, "0123456789abcdef0123456789abcdef".getBytes()), 1);

    @Test
    void roundTripsTenantClientAndExpiry() {
        Instant expiry = Instant.parse("2026-12-06T00:00:00Z");
        UUID nonce = UUID.randomUUID();

        String token = McpToken.issue(KEYRING, TENANT, "cursor", Role.OWNER, expiry, nonce);
        McpToken.Identity identity = McpToken.verify(KEYRING, token, Instant.parse("2026-12-05T23:00:00Z"));

        assertEquals(TENANT, identity.tenant());
        assertEquals("cursor", identity.clientId());
        assertEquals(Role.OWNER, identity.role());
        assertEquals(expiry, identity.expiresAt());
        assertEquals(nonce, identity.nonce());
    }

    @Test
    void refusesExpiredTamperedOrMalformedTokens() {
        String token = McpToken.issue(
                KEYRING, TENANT, "cursor", Role.OWNER, Instant.parse("2026-12-05T23:00:00Z"), UUID.randomUUID());
        Instant now = Instant.parse("2026-12-06T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> McpToken.verify(KEYRING, token, now));
        assertThrows(
                IllegalArgumentException.class, () -> McpToken.verify(KEYRING, token + "x", now.minusSeconds(3600)));
        assertThrows(IllegalArgumentException.class, () -> McpToken.verify(KEYRING, "other.token", now));
        assertThrows(
                IllegalArgumentException.class,
                () -> McpToken.issue(KEYRING, TENANT, "bad client id", Role.OWNER, now, UUID.randomUUID()));
    }
}
