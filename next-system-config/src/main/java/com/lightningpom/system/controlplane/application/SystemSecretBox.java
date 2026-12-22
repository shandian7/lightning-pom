package com.lightningpom.system.controlplane.application;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The AES-GCM envelope the platform's own secrets share: header, 12-byte IV, ciphertext and tag. */
final class SystemSecretBox {

    private static final byte[] MAGIC = "LIGHTNINGPOMBAK1".getBytes(StandardCharsets.US_ASCII);
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private SystemSecretBox() {}

    static byte[] seal(byte[] plain, byte[] key) {
        try {
            byte[] iv = new byte[IV_BYTES];
            SecureRandom.getInstanceStrong().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plain);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.writeBytes(MAGIC);
            out.writeBytes(iv);
            out.writeBytes(ciphertext);
            return out.toByteArray();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the secret could not be sealed", e);
        }
    }

    static byte[] open(byte[] sealed, byte[] key) {
        try {
            if (sealed.length < MAGIC.length + IV_BYTES + TAG_BITS / 8) {
                throw new IllegalStateException("the sealed secret is truncated");
            }
            for (int i = 0; i < MAGIC.length; i++) {
                if (sealed[i] != MAGIC[i]) {
                    throw new IllegalStateException("the sealed secret has no known header");
                }
            }
            byte[] iv = Arrays.copyOfRange(sealed, MAGIC.length, MAGIC.length + IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(Arrays.copyOfRange(sealed, MAGIC.length + IV_BYTES, sealed.length));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the secret cannot be opened with this key", e);
        }
    }
}
