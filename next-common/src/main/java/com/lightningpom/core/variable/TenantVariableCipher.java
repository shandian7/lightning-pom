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
package com.lightningpom.core.variable;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens one tenant variable's value.
 *
 * <p>The envelope format belongs to the implementation (the same AES-GCM box every other credential uses);
 * this port exists so {@code core} can merge values without knowing how they are stored. A plaintext variable
 * never reaches it - the caller stores the value as written.
 */
public interface TenantVariableCipher {

    SealedSecret seal(String plaintext);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    String open(SealedSecret sealed);
}
