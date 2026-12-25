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
package com.lightningpom.system.core.variable;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.core.variable.TenantVariableStore;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The stored set, opened once per run.
 *
 * <p>Every row is read in one statement and secrets are opened here, not in the renderer: the renderer treats a
 * value as data whether it came from a plaintext column or an envelope, and a decryption failure has to name the
 * variable rather than surface as a template error with no name.
 *
 * <p>No caching. A run is not hot enough for a cache to earn its invalidation problem, and a stale variable in a
 * build is a wrong artifact rather than a slow page.
 */
public final class StoredTenantVariables implements TenantVariableResolver {

    private final TenantVariableStore store;
    private final TenantVariableCipher cipher;

    public StoredTenantVariables(TenantVariableStore store, TenantVariableCipher cipher) {
        this.store = store;
        this.cipher = cipher;
    }

    @Override
    public Map<String, String> values(TenantId tenant) {
        Map<String, String> values = new LinkedHashMap<>();
        for (TenantVariable variable : store.listAll(tenant)) {
            if (variable.isSecret()) {
                try {
                    values.put(variable.key(), cipher.open(variable.sealed()));
                } catch (IllegalStateException closed) {
                    throw new IllegalStateException(
                            "tenant variable '" + variable.key() + "' cannot be opened by this deployment's keyring",
                            closed);
                }
            } else {
                values.put(variable.key(), variable.plainValue());
            }
        }
        return Map.copyOf(values);
    }
}
