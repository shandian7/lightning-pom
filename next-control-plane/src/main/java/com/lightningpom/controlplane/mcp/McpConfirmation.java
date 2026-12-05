package com.lightningpom.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The two-step gate for a write or destructive tool: the first call returns a short-lived preview token bound
 * to the tool, the exact arguments and the client; the second call must present it with {@code confirm=true}.
 * The token is signed with the active keyring key, so it cannot be replayed after a rotation or expiry.
 */
public final class McpConfirmation {

    public static final String PREFIX = "lpc.";

    private McpConfirmation() {}

    public static String issue(
            CredentialKeyring keyring,
            TenantId tenant,
            String clientId,
            String tool,
            Map<String, Object> args,
            Instant expiresAt) {
        String payload = tenant.value() + "|" + clientId + "|" + tool + "|" + digest(args) + "|"
                + expiresAt.toEpochMilli() + "|" + UUID.randomUUID();
        String encoded = encode(payload.getBytes(StandardCharsets.UTF_8));
        return PREFIX + encoded + "." + sign(keyring, encoded);
    }

    public static void verify(
            CredentialKeyring keyring,
            String token,
            TenantId tenant,
            String clientId,
            String tool,
            Map<String, Object> args,
            Instant now) {
        if (token == null || !token.startsWith(PREFIX)) {
            throw new IllegalArgumentException("a confirmation token is required");
        }
        String[] parts = token.substring(PREFIX.length()).split("\\.", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("a confirmation token is malformed");
        }
        if (!MessageDigest.isEqual(
                sign(keyring, parts[0]).getBytes(StandardCharsets.UTF_8), parts[1].getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("a confirmation token signature did not verify");
        }
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("a confirmation token payload is not base64url", malformed);
        }
        String[] fields = payload.split("\\|", -1);
        if (fields.length != 6) {
            throw new IllegalArgumentException("a confirmation token payload is incomplete");
        }
        if (!fields[0].equals(tenant.value().toString())
                || !fields[1].equals(clientId)
                || !fields[2].equals(tool)
                || !fields[3].equals(digest(args))) {
            throw new IllegalArgumentException("a confirmation token does not match this call");
        }
        if (Instant.ofEpochMilli(Long.parseLong(fields[4])).isBefore(now)) {
            throw new IllegalArgumentException("a confirmation token has expired");
        }
    }

    private static String digest(Map<String, Object> args) {
        try {
            Map<String, Object> canonical = new java.util.TreeMap<>(args == null ? Map.of() : args);
            canonical.remove("confirm");
            canonical.remove("confirmationToken");
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(McpJson.write(canonical).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String sign(CredentialKeyring keyring, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyring.active(), "HmacSHA256"));
            return encode(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 is not available", failure);
        }
    }
}
