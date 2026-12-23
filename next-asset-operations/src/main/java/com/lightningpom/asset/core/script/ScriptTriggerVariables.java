package com.lightningpom.asset.core.script;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The fixed parameter set a trigger carries (M15-4).
 *
 * <p>The names are the same ones {@link ScriptTemplate} substitutes - letters, digits and underscores, starting
 * with a letter or underscore - because a key outside that rule could never be expanded and would sit on the row
 * looking like it did something. The limits match the batch slice's variables for the same reason: a trigger is
 * a saved request, and a saved request that accepts more than an interactive one would be a second, weaker door
 * into the same expansion code.
 *
 * <p>Values are plaintext. Secrets are deliberately not accepted here: a webhook caller would have to send one
 * to keep it out of the row, and the whole point of fixing the parameters at creation time is that the caller
 * sends nothing but the token. Anything confidential belongs on the interactive route, which resolves
 * {@code secretRefs} per run.
 */
public final class ScriptTriggerVariables {

    public static final int MAX_VARIABLES = 32;

    public static final int MAX_VALUE_CHARS = 2_048;

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private ScriptTriggerVariables() {}

    /**
     * @throws IllegalArgumentException when a name is not a placeholder name, a value is missing, too long or
     *     carries a NUL, or the map holds more entries than a trigger may save
     */
    public static Map<String, String> validated(Map<String, String> variables) {
        if (variables == null || variables.isEmpty()) {
            return Map.of();
        }
        if (variables.size() > MAX_VARIABLES) {
            throw new IllegalArgumentException("a trigger may carry at most " + MAX_VARIABLES + " variables");
        }
        Map<String, String> fixed = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            String name = entry.getKey();
            if (name == null || !NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("'" + name + "' is not a placeholder name");
            }
            String value = entry.getValue();
            if (value == null || value.length() > MAX_VALUE_CHARS) {
                throw new IllegalArgumentException(
                        "variable '" + name + "' is missing or longer than " + MAX_VALUE_CHARS + " characters");
            }
            if (value.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("variable '" + name + "' cannot contain NUL");
            }
            fixed.put(name, value);
        }
        return Map.copyOf(fixed);
    }
}
