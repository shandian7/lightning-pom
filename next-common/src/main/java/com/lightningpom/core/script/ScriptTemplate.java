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
package com.lightningpom.core.script;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Turns a stored script body into what a dispatch carries, expanding {@code ${name}} placeholders from the
 * values supplied for this run.
 *
 * <p>The placeholder scan is shared by both script kinds. A shell body gets one rendered string, with every
 * value quoted; an ARGV element gets its own rendered string, with the value inserted as data because there is
 * no shell to interpret it.
 *
 * <p>One placeholder syntax and nothing else: {@code ${name}} with a name made of letters, digits and
 * underscores, not a shell expression, not a default value, not a nested template. Anything else between
 * braces is refused rather than passed through, because a body that looks like it substituted something and
 * did not is worse than one that says why.
 *
 * <p>Every substituted value is wrapped in single quotes, with each embedded {@code '} written as
 * {@code '\''}. The expansion supplies its own quoting, so a placeholder is written bare in the body:
 * {@code echo ${name}}. That is the injection boundary the design asks for: a value such as
 * {@code '; rm -rf /} becomes one literal argument to the shell, not a second command.
 *
 * <p>Variables and secrets share one namespace. A name supplied in both maps is ambiguous and refused
 * rather than silently letting one win; the caller knows which of the two it meant.
 *
 * <p>Rendering is pure. Nothing here reads a store or writes a chain: the plaintext of a secret stays in the
 * caller's memory and is handed only to the dispatch that needs it.
 */
public final class ScriptTemplate {

    /** The names a placeholder may use. The same rule applies to the keys of both supplied maps. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private ScriptTemplate() {}

    /**
     * @param variables values supplied by the operator for this run
     * @param secrets   plaintext credentials resolved for this run; treated exactly like variables after this
     *                  method returns, and never persisted or recorded by it
     * @throws ScriptTemplateException when a placeholder is malformed or has no value, a name is supplied
     *                                 twice, a supplied key is not a placeholder name, or a value cannot be an
     *                                 argument (it carries a NUL)
     */
    public static String render(String body, Map<String, String> variables, Map<String, String> secrets) {
        return render(body, merge(variables, secrets), ScriptTemplate::shellSingleQuoted);
    }

    /**
     * Expands one ARGV element without shell quoting.
     *
     * <p>An ARGV script is dispatched as a vector, so a value is not a shell word: it is the whole argument.
     * The placeholder rules are the same as {@link #render} - one syntax, every placeholder supplied, one
     * value per name - but the substituted value is not wrapped in quotes and its metacharacters are data.
     */
    public static String renderArgument(String text, Map<String, String> variables, Map<String, String> secrets) {
        return render(text, merge(variables, secrets), value -> value);
    }

    /** Expands every element of an argv vector with the same placeholder rules, without shell quoting. */
    public static List<String> renderArgv(
            List<String> argv, Map<String, String> variables, Map<String, String> secrets) {
        Map<String, String> values = merge(variables, secrets);
        return argv.stream()
                .map(argument -> render(argument, values, value -> value))
                .toList();
    }

    private static String render(String body, Map<String, String> values, UnaryOperator<String> substitution) {
        Objects.requireNonNull(body, "body");

        StringBuilder rendered = new StringBuilder(body.length() + 16);
        Set<String> missing = new LinkedHashSet<>();
        int index = 0;
        while (index < body.length()) {
            int start = body.indexOf("${", index);
            if (start < 0) {
                rendered.append(body, index, body.length());
                break;
            }
            rendered.append(body, index, start);
            int close = body.indexOf('}', start + 2);
            if (close < 0) {
                throw new ScriptTemplateException("a placeholder starting at index " + start + " has no closing '}'");
            }
            String name = body.substring(start + 2, close);
            if (!NAME.matcher(name).matches()) {
                throw new ScriptTemplateException("'${" + name + "}' is not a placeholder: a name is letters,"
                        + " digits and underscores, and there are no defaults or expressions");
            }
            String value = values.get(name);
            if (value == null) {
                missing.add(name);
            } else {
                rendered.append(substitution.apply(value));
            }
            index = close + 1;
        }

        if (!missing.isEmpty()) {
            throw new ScriptTemplateException("no value supplied for placeholder(s) "
                    + missing.stream().map(name -> "${" + name + "}").toList()
                    + "; supply each as a variable or point it at an asset credential");
        }
        return rendered.toString();
    }

    private static Map<String, String> merge(Map<String, String> variables, Map<String, String> secrets) {
        Map<String, String> merged = new LinkedHashMap<>();
        putAll(merged, variables, "variables");
        putAll(merged, secrets, "secretRefs");
        return merged;
    }

    private static void putAll(Map<String, String> merged, Map<String, String> supplied, String what) {
        if (supplied == null) {
            return;
        }
        supplied.forEach((name, value) -> {
            if (name == null || !NAME.matcher(name).matches()) {
                throw new ScriptTemplateException(what + " key '" + name + "' is not a placeholder name");
            }
            if (value == null) {
                throw new ScriptTemplateException("no value supplied for " + what + " '" + name + "'");
            }
            if (value.indexOf('\0') >= 0) {
                throw new ScriptTemplateException(
                        "the value for '" + name + "' carries a NUL character," + " which cannot be an argument");
            }
            if (merged.putIfAbsent(name, value) != null) {
                throw new ScriptTemplateException("'" + name + "' is supplied as both a variable and a"
                        + " secret reference; one placeholder cannot mean two values");
            }
        });
    }

    /**
     * The whole value as one POSIX shell word. The quotes are part of the expansion: a value that contains
     * a quote is closed, escaped and reopened so it can never end the argument early.
     */
    static String shellSingleQuoted(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
