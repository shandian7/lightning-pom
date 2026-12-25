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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The frontend slot is only as good as the last build, and nothing in the reactor was checking that.
 *
 * <p>Maven does not run npm, so a commit that edits {@code ui/src} and forgets {@code pnpm build} leaves the
 * delivered artifact describing the previous source. Two batches of mutations in the round that taught this
 * project to read the artifact instead of the exit code were void for exactly that reason - the browser was
 * served a jar built from the old sources, and every reading looked plausible. This class is the machine for
 * that: the build writes a digest of its own inputs into the resources the control plane ships, and a green
 * gate now means the slot agrees with the sources sitting next to it.
 *
 * <p>The digest covers the inputs that can change the artifact - the sources, the two configs, the lockfile
 * and whatever is copied verbatim from {@code public/}. It deliberately leaves out prose: a README edit is
 * not a stale bundle.
 */
class UiSlotFreshnessTest {

    private static final List<String> INPUT_FILES =
            List.of("index.html", "vite.config.ts", "tsconfig.json", "pnpm-lock.yaml");

    private static final List<String> INPUT_DIRS = List.of("src", "public");

    /**
     * OS litter that Finder or Explorer drops into a walked directory. Not build inputs, and the
     * digest used to count them anyway: a stamp computed while a {@code .DS_Store} sat in
     * {@code ui/src} described an input list no fresh checkout of the same commit could reproduce,
     * and the gate reddened for every clone until the litter vanished again. The same two names are
     * filtered on the vite side that writes this stamp.
     */
    private static final List<String> IGNORED_INPUT_NAMES = List.of(".DS_Store", "Thumbs.db");

    @Test
    void theBuildLeavesADigestOfItsOwnInputsBesideTheSlot() throws IOException {
        List<String> lines = Files.readAllLines(stamp(), StandardCharsets.UTF_8);
        assertTrue(
                lines.stream().anyMatch(l -> l.startsWith("sha256=")),
                "the slot has no source digest at " + stamp()
                        + " - `pnpm build` in ui/ writes it, so either the frontend was never built here or the build"
                        + " stopped writing it, and in both cases the delivered bundle is describing some other tree");
        assertTrue(
                lines.stream().anyMatch(l -> l.startsWith("inputs=")),
                "the digest is there without the count of"
                        + " files behind it, which is the same claim made unanswerable: a wrong input list still produces"
                        + " a well-formed hash");
    }

    @Test
    void theSlotMatchesTheSourcesInThisCheckout() throws IOException {
        Calculated now = calculate(uiRoot());
        List<String> lines = Files.readAllLines(stamp(), StandardCharsets.UTF_8);
        String recorded = value(lines, "sha256=");
        String inputs = value(lines, "inputs=");
        assertEquals(
                now.hex,
                recorded,
                "ui/src has been edited without rebuilding the frontend slot: the bundle"
                        + " committed under next-access-gateway/src/main/resources/static was made from a tree whose digest"
                        + " is " + recorded + " while this checkout says " + now.hex + " (" + inputs
                        + " inputs recorded,"
                        + " " + now.files.size() + " found now). Run `pnpm build` in ui/ and commit both together.");
        assertEquals(
                String.valueOf(now.files.size()),
                inputs,
                "the input list the build saw is not the list this"
                        + " checkout has - the same file count can hide a renamed input, so the count is compared apart"
                        + " from the digest");
    }

    @Test
    void twoDifferentSourceTreesGetDifferentDigests() throws IOException {
        Path scratch = Files.createTempDirectory("ui-slot-freshness");
        try {
            Path first = materialize(scratch.resolve("a"));
            Calculated base = calculate(first);
            Files.writeString(first.resolve("src/api.ts"), "// one byte of difference\n", StandardCharsets.UTF_8);
            Calculated changed = calculate(first);
            assertNotEquals(
                    base.hex,
                    changed.hex,
                    "the digest does not move when a source file does, which would"
                            + " make the claim above permanently green");
            assertEquals(
                    base.files.size(),
                    changed.files.size(),
                    "adding content to an existing input changed the"
                            + " file count - the list is being derived from something other than the tree");
            Calculated beforeProse = calculate(first);
            Files.writeString(first.resolve("README.md"), "prose is not a build input\n", StandardCharsets.UTF_8);
            assertEquals(
                    beforeProse.hex,
                    calculate(first).hex,
                    "a prose file moved the digest, so the freshness claim would"
                            + " red on a documentation edit and stop being trusted");
            Files.write(first.resolve("src/.DS_Store"), "junk".getBytes(StandardCharsets.UTF_8));
            Calculated afterJunk = calculate(first);
            assertEquals(
                    beforeProse.hex,
                    afterJunk.hex,
                    "an OS litter file moved the digest, so a Finder"
                            + " artifact in a developer's tree would red every gate built from a clean one");
            assertEquals(
                    beforeProse.files.size(),
                    afterJunk.files.size(),
                    "the litter file changed the input"
                            + " count, which is the exact shape that once stranded a stamp on 18 inputs");
        } finally {
            delete(scratch);
        }
    }

    private static Path uiRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("ui/src")) ? here : here.getParent();
        assertTrue(
                root != null && Files.isDirectory(root.resolve("ui/src")),
                "cannot find ui/src from " + here + " - this class reads the frontend project, so it needs the"
                        + " reactor root");
        return root.resolve("ui");
    }

    private static Path stamp() {
        return uiRoot().getParent().resolve("next-access-gateway/src/main/resources/build/ui-src.stamp");
    }

    private record Calculated(String hex, List<Path> files) {}

    private static Calculated calculate(Path ui) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String name : INPUT_FILES) {
            Path candidate = ui.resolve(name);
            if (Files.isRegularFile(candidate)) {
                files.add(candidate);
            }
        }
        for (String dir : INPUT_DIRS) {
            Path root = ui.resolve(dir);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                        .filter(path ->
                                !IGNORED_INPUT_NAMES.contains(path.getFileName().toString()))
                        .forEach(files::add);
            }
        }
        files.sort(Comparator.comparing(path -> relative(ui, path)));
        MessageDigest outer = sha256();
        for (Path file : files) {
            String path = relative(ui, file);
            String content;
            try {
                content = HexFormat.of().formatHex(sha256().digest(Files.readAllBytes(file)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            outer.update((path + "\n" + content + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return new Calculated(HexFormat.of().formatHex(outer.digest()), files);
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String value(List<String> lines, String prefix) {
        return lines.stream()
                .filter(l -> l.startsWith(prefix))
                .map(l -> l.substring(prefix.length()).trim())
                .findFirst()
                .orElse("");
    }

    /** A tree with the same shape as ui/, so the sample exercises the real list rather than a stub. */
    private static Path materialize(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("src"));
        Files.createDirectories(dir.resolve("public/assets"));
        Files.writeString(dir.resolve("src/api.ts"), "export const a = 1;\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("src/messages-zh.ts"), "export const zh = {};\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("public/assets/shell.css"), "body{font:inherit}\n", StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("index.html"),
                "<html><body><div id=\"lightningpom-shell\"></div></body></html>\n",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("vite.config.ts"), "export default {};\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("tsconfig.json"), "{}\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("pnpm-lock.yaml"), "lockfileVersion: 9\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("README.md"), "prose\n", StandardCharsets.UTF_8);
        return dir;
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> all = new ArrayList<>(walk.toList());
            all.sort(Comparator.reverseOrder());
            for (Path p : all) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
    }
}
