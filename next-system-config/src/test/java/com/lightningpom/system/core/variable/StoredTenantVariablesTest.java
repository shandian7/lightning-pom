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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The one merge a run performs: every row of the tenant set, secrets opened here.
 *
 * <p>The renderer treats a value as data whether it arrived plaintext or sealed, so the open happens in this
 * class and a keyring that cannot open a row has to name the variable. A template error with no name is what
 * the design refuses, and that refusal is the assertion below.
 */
class StoredTenantVariablesTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    /** Opens back whatever {@link #seal} produced; a closed keyring is simulated by throwing on open. */
    private static final class FakeCipher implements TenantVariableCipher {
        private boolean closed;

        @Override
        public SealedSecret seal(String plaintext) {
            return new SealedSecret("sealed:" + plaintext, 1);
        }

        @Override
        public String open(SealedSecret sealed) {
            if (closed) {
                throw new IllegalStateException("closed");
            }
            return sealed.ciphertext().substring("sealed:".length());
        }
    }

    private static final class Store implements TenantVariableStore {
        private final List<TenantVariable> rows;

        Store(List<TenantVariable> rows) {
            this.rows = rows;
        }

        @Override
        public PageResult<TenantVariable> page(TenantId tenant, PageRequest request) {
            throw new UnsupportedOperationException("the run path reads every row at once");
        }

        @Override
        public List<TenantVariable> listAll(TenantId tenant) {
            return rows;
        }

        @Override
        public Optional<TenantVariable> find(TenantId tenant, String key) {
            return rows.stream().filter(v -> v.key().equals(key)).findFirst();
        }

        @Override
        public void save(TenantVariable variable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, String key) {
            throw new UnsupportedOperationException();
        }
    }

    private static TenantVariable plaintext(String key, String value) {
        return new TenantVariable(TENANT, key, value, null, NOW, "tester", NOW, "tester");
    }

    private static TenantVariable secret(String key, SealedSecret sealed) {
        return new TenantVariable(TENANT, key, null, sealed, NOW, "tester", NOW, "tester");
    }

    @Test
    void passesPlaintextThroughAndOpensSecretsIntoOneMap() {
        FakeCipher cipher = new FakeCipher();
        StoredTenantVariables variables = new StoredTenantVariables(
                new Store(List.of(plaintext("A", "1"), secret("B", cipher.seal("two")))), cipher);

        assertEquals(Map.of("A", "1", "B", "two"), variables.values(TENANT));
    }

    @Test
    void namesTheVariableWhenThisDeploymentsKeyringCannotOpenIt() {
        FakeCipher cipher = new FakeCipher();
        cipher.closed = true;
        StoredTenantVariables variables =
                new StoredTenantVariables(new Store(List.of(secret("B", cipher.seal("two")))), cipher);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> variables.values(TENANT));
        assertTrue(refused.getMessage().contains("B"), refused.getMessage());
    }

    @Test
    void handsOutAMapNoCallerCanChange() {
        FakeCipher cipher = new FakeCipher();
        StoredTenantVariables variables = new StoredTenantVariables(new Store(List.of(plaintext("A", "1"))), cipher);

        assertThrows(
                UnsupportedOperationException.class,
                () -> variables.values(TENANT).put("B", "2"));
    }
}
