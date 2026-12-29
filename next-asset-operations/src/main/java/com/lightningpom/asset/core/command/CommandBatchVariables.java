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
package com.lightningpom.asset.core.command;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The validation rules for the variables and secret references a batch carries. The rules live in the
 * domain; the JSON encoding of the stored row lives in the JDBC adapter, so the core stays free of any JSON
 * library. Secrets are references to an asset id, never the credential.
 */
public final class CommandBatchVariables {

    public static final int MAX_VARIABLES = 32;
    public static final int MAX_SECRET_REFS = 8;
    public static final int MAX_VALUE_CHARS = 2_048;

    /** The same names a script placeholder accepts; a key outside it could never be substituted. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private CommandBatchVariables() {}

    public static void validate(Map<String, String> variables, Map<String, String> secretRefs) {
        validateVariables(variables);
        validateSecretRefs(secretRefs);
        requireDisjoint(variables, secretRefs);
    }

    private static void validateVariables(Map<String, String> variables) {
        if (variables == null) {
            return;
        }
        if (variables.size() > MAX_VARIABLES) {
            throw new IllegalArgumentException("variables may carry at most " + MAX_VARIABLES + " entries");
        }
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            requireName(entry.getKey(), "variable");
            String value = entry.getValue();
            if (value == null || value.length() > MAX_VALUE_CHARS) {
                throw new IllegalArgumentException("variable '" + entry.getKey() + "' is missing or too long");
            }
            if (value.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("variable values cannot contain NUL");
            }
        }
    }

    private static void validateSecretRefs(Map<String, String> secretRefs) {
        if (secretRefs == null) {
            return;
        }
        if (secretRefs.size() > MAX_SECRET_REFS) {
            throw new IllegalArgumentException("secretRefs may carry at most " + MAX_SECRET_REFS + " entries");
        }
        for (Map.Entry<String, String> entry : secretRefs.entrySet()) {
            requireName(entry.getKey(), "secretRef");
            try {
                UUID.fromString(Objects.requireNonNullElse(entry.getValue(), ""));
            } catch (IllegalArgumentException _) {
                throw new IllegalArgumentException("secretRefs." + entry.getKey() + " must be an asset id");
            }
        }
    }

    private static void requireDisjoint(Map<String, String> variables, Map<String, String> secretRefs) {
        if (variables == null || secretRefs == null) {
            return;
        }
        for (String name : variables.keySet()) {
            if (secretRefs.containsKey(name)) {
                throw new IllegalArgumentException("'" + name + "' is supplied as both a variable and a secret");
            }
        }
    }

    private static void requireName(String name, String what) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("a " + what + " name is letters, digits and underscores");
        }
    }
}
