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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The expansion boundary: one placeholder syntax, every supplied value one quoted shell word, and nothing
 * left silently empty.
 *
 * <p>The last test runs a real POSIX shell. It is the only evidence that the quoting rule is a rule rather
 * than a string that looks right: the value it carries closes a quote, starts a second command and comments
 * out the rest, which is exactly the shape a caller would use if the expansion were naive. Removing the
 * escaping turns it red on the assertion that the value arrived as one argument.
 */
class ScriptTemplateTest {

    @Test
    void anArgumentIsSubstitutedWithoutAShellQuote() {
        assertEquals(
                "api; rm -rf /",
                ScriptTemplate.renderArgument("${value}", Map.of("value", "api; rm -rf /"), Map.of()),
                "an ARGV value is the whole argument: metacharacters are data, not shell syntax");
        assertEquals(
                "echo a b",
                ScriptTemplate.renderArgument("echo ${value}", Map.of("value", "a b"), Map.of()),
                "only the placeholder is replaced; the surrounding argument text is untouched");
    }

    @Test
    void anArgvVectorIsExpandedElementByElement() {
        List<String> rendered = ScriptTemplate.renderArgv(
                List.of("printf", "%s", "${value}"), Map.of("value", "'; echo PWNED"), Map.of());

        assertEquals(
                List.of("printf", "%s", "'; echo PWNED"),
                rendered,
                "no element gains quotes from the expansion, and every element keeps its identity");
    }

    @Test
    void theArgvExpansionSharesThePlaceholderRules() {
        assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.renderArgv(List.of("echo", "${missing}"), Map.of(), Map.of()));
        assertThrows(
                ScriptTemplateException.class, () -> ScriptTemplate.renderArgument("echo ${a-b}", Map.of(), Map.of()));
        assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.renderArgv(List.of("echo", "${same}"), Map.of("same", "a"), Map.of("same", "b")));
    }

    @Test
    void aVariableBecomesOneQuotedShellWord() {
        assertEquals("echo 'a b'", ScriptTemplate.render("echo ${name}", Map.of("name", "a b"), Map.of()));
    }

    @Test
    void variablesAndSecretsExpandInTheSamePass() {
        String rendered = ScriptTemplate.render(
                "mysql -p${dbPass} -h ${host}", Map.of("host", "db.internal"), Map.of("dbPass", "s3cr3t"));

        assertEquals("mysql -p's3cr3t' -h 'db.internal'", rendered);
    }

    @Test
    void aRepeatedPlaceholderIsExpandedEveryTime() {
        assertEquals("echo 'x' 'x'", ScriptTemplate.render("echo ${v} ${v}", Map.of("v", "x"), Map.of()));
    }

    @Test
    void aBodyWithoutPlaceholdersIsUnchanged() {
        String body = "#!/bin/sh\nset -eu\necho \"$HOME\"\n";
        assertEquals(body, ScriptTemplate.render(body, Map.of(), Map.of()));
    }

    @Test
    void anUnprovidedPlaceholderIsRefusedAndNamed() {
        ScriptTemplateException refused = assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.render("echo ${one} ${two}", Map.of("one", "x"), Map.of()));

        assertTrue(refused.getMessage().contains("${two}"), refused.getMessage());
        assertFalse(
                refused.getMessage().contains("${one}"),
                "only the missing placeholder is named: " + refused.getMessage());
    }

    @Test
    void aPlaceholderThatIsNotANameIsRefusedRatherThanPassedThrough() {
        assertThrows(ScriptTemplateException.class, () -> ScriptTemplate.render("echo ${a-b}", Map.of(), Map.of()));
        assertThrows(
                ScriptTemplateException.class, () -> ScriptTemplate.render("echo ${a:-default}", Map.of(), Map.of()));
        assertThrows(ScriptTemplateException.class, () -> ScriptTemplate.render("echo ${unclosed", Map.of(), Map.of()));
        assertThrows(ScriptTemplateException.class, () -> ScriptTemplate.render("echo ${}", Map.of(), Map.of()));
    }

    @Test
    void oneNameCannotMeanBothAVariableAndASecret() {
        ScriptTemplateException refused = assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.render("echo ${same}", Map.of("same", "a"), Map.of("same", "b")));

        assertTrue(refused.getMessage().contains("same"), refused.getMessage());
    }

    @Test
    void suppliedKeysMustBePlaceholderNames() {
        assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.render("echo", Map.of("not-a-name", "x"), Map.of()));
        assertThrows(
                ScriptTemplateException.class,
                () -> ScriptTemplate.render("echo", Map.of(), Map.of("with space", "x")));
    }

    @Test
    void aValueThatCannotBeAnArgumentIsRefused() {
        ScriptTemplateException refused = assertThrows(
                ScriptTemplateException.class, () -> ScriptTemplate.render("echo ${v}", Map.of("v", "a\0b"), Map.of()));

        assertTrue(refused.getMessage().contains("NUL"), refused.getMessage());
    }

    @Test
    void aValueThatClosesTheQuoteIsClosedEscapedAndReopened() {
        String value = "'; echo PWNED; #";

        String rendered = ScriptTemplate.render("printf '%s\\n' ${payload}", Map.of("payload", value), Map.of());

        assertEquals(
                "printf '%s\\n' ''\\''; echo PWNED; #'",
                rendered, "the quote must be closed, escaped and reopened, not removed");
    }

    /**
     * The real shell witness. A value carrying a quote, a command separator, a command substitution, a
     * backtick substitution, a newline and a backslash must reach the command as exactly one argument; if the
     * escaping is removed the shell runs the second command and the output stops matching.
     */
    @Test
    void aValueWithShellMetacharactersStaysOneArgument() throws IOException, InterruptedException {
        Assumptions.assumeTrue(
                !System.getProperty("os.name").toLowerCase().contains("windows")
                        && Files.isExecutable(Path.of("/bin/sh")),
                "the quoting rule is POSIX shell syntax, and this machine has no /bin/sh to measure it with");

        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("payload", "'; echo PWNED; #\n$(id)\n`id`\n\\");
        String rendered = ScriptTemplate.render("printf '%s\\n' ${payload}", variables, Map.of());

        Process shell = new ProcessBuilder("/bin/sh", "-c", rendered)
                .redirectErrorStream(true)
                .start();
        String output = new String(shell.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = shell.waitFor();

        assertEquals(0, exit, "the shell must not have run a second command: " + output);
        assertEquals(
                variables.get("payload") + "\n",
                output,
                "the value must arrive as one literal argument, not as shell syntax");
    }
}
