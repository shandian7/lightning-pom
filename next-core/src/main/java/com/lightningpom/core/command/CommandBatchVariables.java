package com.lightningpom.core.command;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The validation rules for the variables and secret references a batch carries (M15-3). The rules live in the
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
        if (variables != null) {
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
        if (secretRefs != null) {
            if (secretRefs.size() > MAX_SECRET_REFS) {
                throw new IllegalArgumentException("secretRefs may carry at most " + MAX_SECRET_REFS + " entries");
            }
            for (Map.Entry<String, String> entry : secretRefs.entrySet()) {
                requireName(entry.getKey(), "secretRef");
                try {
                    UUID.fromString(entry.getValue());
                } catch (IllegalArgumentException | NullPointerException malformed) {
                    throw new IllegalArgumentException("secretRefs." + entry.getKey() + " must be an asset id");
                }
            }
        }
        if (variables != null && secretRefs != null) {
            for (String name : variables.keySet()) {
                if (secretRefs.containsKey(name)) {
                    throw new IllegalArgumentException("'" + name + "' is supplied as both a variable and a secret");
                }
            }
        }
    }

    private static void requireName(String name, String what) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("a " + what + " name is letters, digits and underscores");
        }
    }
}
