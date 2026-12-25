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
