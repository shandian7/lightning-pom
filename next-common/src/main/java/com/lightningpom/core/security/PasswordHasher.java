package com.lightningpom.core.security;

/**
 * Turns a password into a stored verifier. Nothing here can be inverted to recover the password, and
 * the encoded result is what gets persisted.
 *
 * <p>Passwords travel as {@code char[]} rather than {@code String}: a String cannot be cleared and
 * stays reachable on the heap for the life of the process, which is a poor property for a product
 * that ends up holding the keys to customer machines.
 */
public interface PasswordHasher {

    String hash(char[] password);

    /**
     * Constant-time verification. Returns false for a null password, a null encoded value or a
     * malformed stored hash rather than throwing, so a login attempt cannot probe storage state.
     */
    boolean matches(char[] password, String encoded);

    /**
     * Runs the expensive path against a fixed value. Callers use this when a name is unknown, so that
     * "no such user" and "wrong password" take the same time.
     */
    void burn(char[] password);
}
