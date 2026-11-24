package com.lightningpom.protocol;

import java.security.MessageDigest;
import java.util.Objects;

/**
 * Fixed-length binary material (public keys, signatures, nonces, digests) carried as hex.
 *
 * <p>Hex rather than {@code byte[]} because a record holding a {@code byte[]} compares by reference,
 * and a final class wrapping one is invisible to bean serializers unless a custom module is
 * registered for it. Hex keeps value semantics, survives JSON round trips untouched, and is what
 * {@link #toString()} shows anyway.
 *
 * <p>{@code toString()} reports only the length, so logging a frame never prints key material.
 */
public record OpaqueBytes(String hex) {

    private static final char[] DIGITS = "0123456789abcdef".toCharArray();

    public OpaqueBytes {
        Objects.requireNonNull(hex, "hex");
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException("hex length must be even");
        }
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                throw new IllegalArgumentException("not a hex digit at index " + i);
            }
        }
        hex = hex.toLowerCase();
    }

    public static OpaqueBytes of(byte[] value) {
        Objects.requireNonNull(value, "value");
        char[] out = new char[value.length * 2];
        for (int i = 0; i < value.length; i++) {
            out[i * 2] = DIGITS[(value[i] >> 4) & 0xF];
            out[i * 2 + 1] = DIGITS[value[i] & 0xF];
        }
        return new OpaqueBytes(new String(out));
    }

    public static OpaqueBytes fromHex(String hex) {
        return new OpaqueBytes(hex);
    }

    public byte[] bytes() {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] =
                    (byte) ((Character.digit(hex.charAt(i * 2), 16) << 4) + Character.digit(hex.charAt(i * 2 + 1), 16));
        }
        return out;
    }

    public int length() {
        return hex.length() / 2;
    }

    public String toHex() {
        return hex;
    }

    /**
     * Constant-time comparison, so a verification failure cannot be timed into an oracle.
     */
    public boolean matchesConstantTime(OpaqueBytes other) {
        return other != null && MessageDigest.isEqual(bytes(), other.bytes());
    }

    @Override
    public String toString() {
        return "OpaqueBytes[" + length() + " bytes]";
    }
}
