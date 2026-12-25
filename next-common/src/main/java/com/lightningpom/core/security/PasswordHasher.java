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
