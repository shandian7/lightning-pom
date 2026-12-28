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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Virtual-thread pinning guard for the post-JEP-491 JDK 25 baseline.
 *
 * <p>JEP 491 (JDK 24) removed carrier pinning from {@code synchronized} and {@code Object.wait()}, which
 * is why the services can switch Spring's request threads to virtual threads without rewriting their
 * monitors ({@link MonitorBlockingInventoryTest} still keeps blocking waits out of monitors because they
 * serialise callers, not because they pin). Pinning remains for native frames (JNI and FFM downcalls)
 * and for blocking calls made from a class's static initializer, which holds a JVM-internal lock.
 *
 * <p>This source scan keeps the first-party side of that boundary: main sources declare no {@code native}
 * method or loader/FFM call, and every {@code static { ... }} block contains no blocking wait. The JDBC
 * drivers are the deployment's native boundary — sqlite-jdbc carries a JNI library for the standalone
 * profile, while the MySQL and PostgreSQL drivers are pure Java; that dependency is recorded here rather
 * than hidden behind a green scan.
 */
class VirtualThreadPinningInventoryTest {

    private static final int MINIMUM_JEP_491_RELEASE = 24;

    /** Broader than the tree's class count on purpose: a walk that reads almost nothing proves nothing. */
    private static final int FILE_FLOOR = 500;

    private static final Pattern COMPILER_RELEASE =
            Pattern.compile("<maven\\.compiler\\.release>\\s*(\\d+)\\s*</maven\\.compiler\\.release>");

    private static final Pattern NATIVE_METHOD = Pattern.compile("\\bnative\\b[^;{}]*\\(");

    private static final Pattern NATIVE_LOADER = Pattern.compile(
            "System\\s*\\.\\s*(?:load|loadLibrary)\\s*\\(|Linker\\s*\\.\\s*nativeLinker\\s*\\(|java\\.lang\\.foreign");

    private static final Pattern BLOCKING_CALL = Pattern.compile(
            "Thread\\s*\\.\\s*sleep\\s*\\(|\\.\\s*await\\s*\\(|\\.\\s*join\\s*\\(|\\.\\s*wait\\s*\\(|LockSupport\\s*\\.\\s*park");

    private static final Pattern STATIC_INITIALIZER = Pattern.compile("\\bstatic\\s*\\{");

    @Test
    void theCompilerBaselineKeepsJep491Semantics() {
        String pom = RepoTree.read(RepoTree.root().resolve("pom.xml"));
        Matcher matcher = COMPILER_RELEASE.matcher(pom);
        assertTrue(matcher.find(), "pom.xml does not declare maven.compiler.release");
        int release = Integer.parseInt(matcher.group(1));
        assertTrue(
                release >= MINIMUM_JEP_491_RELEASE,
                "compiler release " + release + " is below JDK " + MINIMUM_JEP_491_RELEASE
                        + ": synchronized/Object.wait pinning returns below JEP 491");
    }

    @Test
    void mainSourcesDeclareNoNativeFrames() throws IOException {
        List<Path> files = MainSources.javaFiles();
        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String code = codeOnly(RepoTree.read(file));
            String location = RepoTree.root().relativize(file).toString().replace('\\', '/');
            if (NATIVE_METHOD.matcher(code).find()) {
                violations.add(location + " declares a native method");
            }
            if (NATIVE_LOADER.matcher(code).find()) {
                violations.add(location + " loads native code or uses the Foreign Function & Memory API");
            }
        }
        assertTrue(files.size() >= FILE_FLOOR, "only " + files.size() + " main sources were scanned");
        assertTrue(
                violations.isEmpty(),
                "a native frame on a virtual thread pins its carrier past the JEP 491 baseline: " + violations);
    }

    @Test
    void staticInitializersContainNoBlockingWait() throws IOException {
        List<Path> files = MainSources.javaFiles();
        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String code = codeOnly(RepoTree.read(file));
            String location = RepoTree.root().relativize(file).toString().replace('\\', '/');
            for (String body : staticInitializerBodies(code)) {
                if (BLOCKING_CALL.matcher(body).find()) {
                    violations.add(location + " static initializer blocks on a wait");
                }
            }
        }
        assertTrue(files.size() >= FILE_FLOOR, "only " + files.size() + " main sources were scanned");
        assertTrue(
                violations.isEmpty(),
                "blocking inside a static initializer holds a JVM lock and can pin a virtual thread: " + violations);
    }

    /** One left-to-right pass strips comments and literals together, so a {@code //} in a string is not a comment. */
    private static final Pattern TOKENS =
            Pattern.compile("(?s)/\\*.*?\\*/|//[^\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])'");

    /** Strips comments and literals so a keyword inside a message cannot look like code. */
    private static String codeOnly(String source) {
        return TOKENS.matcher(source).replaceAll("");
    }

    /** The brace-balanced bodies of every {@code static { ... }} initializer in the code-only source. */
    private static List<String> staticInitializerBodies(String code) {
        List<String> bodies = new ArrayList<>();
        Matcher matcher = STATIC_INITIALIZER.matcher(code);
        while (matcher.find()) {
            int depth = 1;
            int index = matcher.end();
            while (index < code.length() && depth > 0) {
                char current = code.charAt(index);
                if (current == '{') {
                    depth++;
                } else if (current == '}') {
                    depth--;
                }
                index++;
            }
            if (depth == 0) {
                bodies.add(code.substring(matcher.end(), index - 1));
            }
        }
        return bodies;
    }
}
