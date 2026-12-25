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

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Every message the contract declares is either built by somebody outside the contract, or is on this list
 * with a reason.
 *
 * <p>A frame type that nothing ever constructs is invisible in exactly the way the old project was: the
 * protocol module advertises it, {@code MsgType} reserves its number, the codec can carry it, and the two ends
 * never speak it — so "cancel a running command" read as supported until somebody tried it. Both directions
 * are asserted: an unwired payload outside the reserved list fails, and a reserved payload that <em>gains</em>
 * a user fails too, because at that point the reservation note is the lie.
 *
 * <p>The list is empty now: {@code CommandAbort} was the last entry and aborting a running
 * command is wired on both ends. The build frames do not need a reservation here because the
 * runner's dispatcher reads the requests and the worker sends the answers; the control plane's missing
 * branch is registered in {@code MsgTypeReaderInventoryTest} instead. The second claim below is therefore
 * vacuous today and is kept anyway - it is the half of the book that will fire the next time somebody
 * reserves a frame, and deleting it would leave that future reservation unpoliced. Its emptiness is a fact
 * about this tree, not a floor.
 */
class ProtocolWireInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /** Declared by the contract, sent by nobody today. Each entry says why that is not an oversight. */
    private static final Map<String, String> RESERVED = Map.of();

    @Test
    void everyDeclaredMessageIsSentOrExplicitlyReserved() {
        Map<String, Set<String>> users = usersOfEach();
        List<String> unwired = new ArrayList<>();
        for (JavaClass record : payloadRecords()) {
            if (!isSent(record, users) && !RESERVED.containsKey(record.getSimpleName())) {
                unwired.add(record.getFullName());
            }
        }
        assertTrue(
                unwired.isEmpty(),
                "these protocol messages are declared but carried by nothing outside"
                        + " com.lightningpom.protocol, so the contract promises more than the platform does: " + unwired
                        + "\nif one is deliberately unwired, add it to RESERVED naming the reason and where the"
                        + " feature it stands for actually lives instead");
    }

    @Test
    void reservedMessagesStillHaveNoSender() {
        Map<String, Set<String>> users = usersOfEach();
        List<String> nowSent = new ArrayList<>();
        for (JavaClass record : payloadRecords()) {
            String reason = RESERVED.get(record.getSimpleName());
            if (reason != null && isSent(record, users)) {
                nowSent.add(record.getFullName());
            }
        }
        assertTrue(
                nowSent.isEmpty(),
                "these reserved contract messages now have a user, so the reservation"
                        + " note is stale and has to be replaced by the wiring it describes: " + nowSent
                        + "\nreasons on file: " + RESERVED);
    }

    /**
     * Wiring alone does not say what happens to a frame this build cannot read. The compatibility branches are
     * the contract: unknown type code skipped, malformed body dropped, bad envelope and the removed 2.0 code
     * answered with ERROR. A refactor that removes any of them would otherwise leave this inventory green.
     */
    @Test
    void theCompatibilityBranchesSurviveOnBothEnds() throws IOException {
        String handler = read(
                "next-access-gateway/src/main/java/com/lightningpom/gateway/controlplane/session/AgentFrameRouter.java");
        assertTrue(handler.contains("UnknownFrameTypeException"), "the handler no longer catches unknown type codes");
        assertTrue(
                handler.contains("metrics.frameIgnored(\"unknown-type\")"),
                "an unknown type code is no longer counted as ignored");
        assertTrue(
                handler.contains("metrics.frameIgnored(\"malformed-body\")"),
                "a malformed reply body is no longer dropped as a single frame");
        assertTrue(
                handler.contains("catch (InvalidFrameException malformedEnvelope)"),
                "a malformed envelope no longer has its own refusal branch");

        String codec = read("next-common/src/main/java/com/lightningpom/session/FrameCodec.java");
        assertTrue(
                codec.contains("throw new UnknownFrameTypeException"),
                "the codec no longer distinguishes unknown types");
        assertTrue(codec.contains("REMOVED_COMMAND_DISPATCH"), "the code removed by 2.0 no longer has its own branch");

        String lifecycle = read("next-agent/src/main/java/com/lightningpom/agent/session/AgentSessionLifecycle.java");
        assertTrue(
                lifecycle.contains("catch (InvalidFrameException"),
                "the agent side no longer keeps the session when one frame cannot be read");
    }

    private static String read(String relative) throws IOException {
        return Files.readString(repoRoot().resolve(relative));
    }

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        throw new IllegalStateException("no repository root above " + here);
    }

    /** The message payloads: records declared directly in the protocol package. */
    private static List<JavaClass> payloadRecords() {
        List<JavaClass> out = new ArrayList<>();
        for (JavaClass clazz : CLASSES) {
            if (clazz.isRecord() && clazz.getPackageName().equals("com.lightningpom.protocol")) {
                out.add(clazz);
            }
        }
        return out;
    }

    /** target class name -> the classes that depend on it. */
    private static Map<String, Set<String>> usersOfEach() {
        Map<String, Set<String>> users = new LinkedHashMap<>();
        for (JavaClass clazz : CLASSES) {
            for (Dependency dependency : clazz.getDirectDependenciesFromSelf()) {
                users.computeIfAbsent(dependency.getTargetClass().getFullName(), _ -> new HashSet<>())
                        .add(clazz.getFullName());
            }
        }
        return users;
    }

    /**
     * A payload counts as sent when some class outside the contract depends on it — directly, or through
     * another contract type, which is how a record nested inside a frame that is actually sent counts.
     */
    private static boolean isSent(JavaClass target, Map<String, Set<String>> users) {
        Deque<String> frontier = new ArrayDeque<>(users.getOrDefault(target.getFullName(), Set.of()));
        Set<String> seen = new HashSet<>();
        while (!frontier.isEmpty()) {
            String name = frontier.removeFirst();
            if (!seen.add(name)) {
                continue;
            }
            if (!name.startsWith("com.lightningpom.protocol")) {
                return true;
            }
            frontier.addAll(users.getOrDefault(name, Set.of()));
        }
        return false;
    }
}
