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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One tenant-wide environment variable.
 *
 * <p>A row is either plaintext or sealed, never both: the schema states it, and this record refuses the same
 * two shapes in Java so a caller learns the rule from the message rather than from a constraint violation. The
 * sealed form carries the keyring version that opens it, which is what lets the row be re-sealed without knowing
 * what the value was.
 *
 * <p>The name follows the script placeholder rule because these names are substituted by the same renderer:
 * a name it cannot see would be a row that looks useful and silently is not. Values are bounded at the column's
 * width - MySQL runs STRICT_TRANS_TABLES and refuses an over-long value where SQLite accepts it, so the refusal
 * has to happen before the write and name the limit.
 *
 * <p>Not here: any grouping, environment inheritance or per-script scope. The design deliberately kept one flat
 * tenant-wide set; a hierarchy would turn "which value won" into a question the console has to answer per run.
 */
public record TenantVariable(
        TenantId tenant,
        String key,
        String plainValue,
        SealedSecret sealed,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy) {

    public static final int MAX_KEY_CHARS = 64;

    /** The plaintext column's declared width; a sealed value is TEXT because its length is the envelope's. */
    public static final int MAX_VALUE_CHARS = 4_096;

    /** The same rule {@code ScriptTemplate} applies to a placeholder name. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    public TenantVariable {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        if (key == null || !NAME.matcher(key).matches()) {
            throw new IllegalArgumentException(
                    "a variable name is letters, digits and underscores, starting with a letter or underscore");
        }
        if (key.length() > MAX_KEY_CHARS) {
            throw new IllegalArgumentException("a variable name is at most " + MAX_KEY_CHARS + " characters");
        }
        if ((plainValue == null) == (sealed == null)) {
            throw new IllegalArgumentException(
                    "a variable is either plaintext or sealed, never both and never neither");
        }
        if (plainValue != null && plainValue.length() > MAX_VALUE_CHARS) {
            throw new IllegalArgumentException("a plaintext value is at most " + MAX_VALUE_CHARS + " characters");
        }
    }

    public boolean isSecret() {
        return sealed != null;
    }
}
