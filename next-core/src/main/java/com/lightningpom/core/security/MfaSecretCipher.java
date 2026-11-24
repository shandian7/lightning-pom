package com.lightningpom.core.security;

import java.util.UUID;

/**
 * Encrypts a TOTP secret before it reaches the database.
 *
 * <p>A TOTP secret is a credential: whoever holds it can produce valid codes forever. The delivery's rule for
 * credentials is that the table must not carry one in a usable form, which is why the secret is sealed here and
 * the account id travels as associated data - a ciphertext moved onto another account's row must not decrypt.
 */
public interface MfaSecretCipher {

    String encrypt(UUID userId, byte[] secret);

    byte[] decrypt(UUID userId, String envelope);
}
