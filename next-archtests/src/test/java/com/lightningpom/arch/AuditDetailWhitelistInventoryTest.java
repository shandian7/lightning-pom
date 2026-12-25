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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Every audit detail is built through {@link com.lightningpom.core.audit.AuditDetails} (L9, 2026-11-12).
 * The whitelist itself is only a convention if a new use case can still hand {@code AuditEvent.of} a
 * free-text sentence; this guard makes the convention a build failure. It scans the construction sites
 * and admits a detail argument only when it is an empty literal, an {@code AuditDetails.of/checked}
 * call, the {@code Asset.auditDetail()} accessor (which builds through AuditDetails), a local assigned
 * from AuditDetails in the same file, or a call to a String helper that itself builds through
 * AuditDetails (a pass-through wrapper is judged by what it wraps).
 *
 * <p>Two sites are exempt: the JDBC row mapper reconstructs rows persisted before the whitelist existed,
 * and {@code AuditEvent}'s own factory just forwards its parameter - the callers are what this guard reads.
 */
class AuditDetailWhitelistInventoryTest {

    private static final Pattern CONSTRUCTION = Pattern.compile("(AuditEvent\\.of|new\\s+AuditEvent)\\s*\\(");

    /** Below this many sites the scanner is reading the wrong tree, not a clean one. */
    private static final int SITES_FLOOR = 30;

    private static final Set<String> EXEMPT = Set.of(
            "JdbcAuditRecorder.java", "JdbcAuditReadModelStore.java", "AuditEvent.java", "AuditRecorderTck.java");

    @Test
    void everyAuditDetailIsBuiltThroughTheWhitelist() throws IOException {
        Path root = repoRoot();
        List<String> offenders = new ArrayList<>();
        int sites = 0;
        for (Path source : sources(root)) {
            String text = Files.readString(source, StandardCharsets.UTF_8);
            Matcher matcher = CONSTRUCTION.matcher(text);
            while (matcher.find()) {
                sites++;
                if (EXEMPT.contains(source.getFileName().toString())) {
                    continue;
                }
                boolean isNew = matcher.group(1).startsWith("new");
                int detailIndex = isNew ? 5 : 4;
                List<String> args = arguments(text, matcher.end() - 1);
                String detail =
                        args.size() > detailIndex ? args.get(detailIndex).trim() : "<missing>";
                if (!admitted(detail, text)) {
                    offenders.add(source.getFileName() + ": " + detail);
                }
            }
        }
        assertTrue(
                sites >= SITES_FLOOR,
                "the scan found " + sites + " AuditEvent construction sites, below the floor of " + SITES_FLOOR);
        assertTrue(
                offenders.isEmpty(),
                "these audit details bypass the AuditDetails whitelist (free text or an untracked local):\n"
                        + String.join("\n", offenders));
    }

    private static boolean admitted(String detail, String file) {
        if (detail.equals("\"\"")) {
            return true;
        }
        if (detail.startsWith("AuditDetails.") || detail.endsWith(".auditDetail()")) {
            return true;
        }
        if (detail.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return Pattern.compile("\\b" + Pattern.quote(detail) + "\\s*=\\s*AuditDetails\\.")
                    .matcher(file)
                    .find();
        }
        Matcher call = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*\\((.*)\\)$", Pattern.DOTALL)
                .matcher(detail);
        if (call.matches()) {
            String body = helperBody(file, call.group(1));
            if (body != null && body.contains("AuditDetails.")) {
                return true;
            }
            // A pass-through wrapper (a clip, say) is only as safe as what it wraps.
            List<String> inner = arguments(detail, detail.indexOf('('));
            return !inner.isEmpty() && admitted(inner.getFirst().trim(), file);
        }
        return false;
    }

    /** The body of the String-returning method named {@code name} declared in this file, or null. */
    private static String helperBody(String file, String name) {
        Matcher declaration = Pattern.compile("\\bString\\s+" + Pattern.quote(name) + "\\s*\\(")
                .matcher(file);
        if (!declaration.find()) {
            return null;
        }
        int brace = file.indexOf('{', declaration.end());
        if (brace < 0) {
            return null;
        }
        int depth = 0;
        for (int i = brace; i < file.length(); i++) {
            char c = file.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return file.substring(brace, i + 1);
                }
            }
        }
        return null;
    }

    /** The top-level arguments of the call whose '(' is at {@code open}, across lines and nested calls. */
    private static List<String> arguments(String text, int open) {
        List<String> args = new ArrayList<>();
        int depth = 0;
        int start = open + 1;
        boolean inString = false;
        boolean inChar = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    args.add(text.substring(start, i));
                    return args;
                }
            } else if (c == ',' && depth == 1) {
                args.add(text.substring(start, i));
                start = i + 1;
            }
        }
        return args;
    }

    private static List<Path> sources(Path root) throws IOException {
        // Every service and shared module can write audit rows now, so the scan covers the whole main tree.
        return MainSources.javaFiles();
    }

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-common")) ? here : here.getParent();
        if (root == null || !Files.isDirectory(root.resolve("next-common"))) {
            throw new IllegalStateException("cannot find the repository root from " + here);
        }
        return root;
    }
}
