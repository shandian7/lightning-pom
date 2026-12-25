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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Where the main source tree acquires an operating-system resource, and which release answers for it.
 *
 * <p>This inventory turned the lifecycle item of the quality baseline into a machine. The claim the
 * machine makes is narrow and two-sided: every acquisition the grammar below finds in {@code next-*}/src/main
 * is claimed by exactly one row of {@code next-archtests/lifecycle-sites.tsv}, and every row still describes
 * the tree it was written against - same acquisition shapes, same counts, same file. A new executor, socket,
 * child process, temp file, held stream, connection pool checkout, docker client or scheduler lease therefore
 * cannot enter the tree without someone writing down what releases it. A release anchor that no longer exists
 * reds the same way, so the registry cannot rot silently while still reading as coverage.
 *
 * <p>What each release kind actually proves, and what it does not:
 *
 * <ul>
 *   <li>{@code try} - machine-proven: the claimed hit sits in a try-with-resources header, so the close runs
 *       on every exit path javac can see.
 *   <li>{@code close:}/{@code move:}/{@code owned:}/{@code ttl:}/{@code detached:} - machine-proven that the
 *       named anchor is in the same file (and, for {@code try}, on that call). It is <em>not</em> proven that
 *       the anchor runs on every path; that is what the note, the code review and the named tests are for.
 *   <li>{@code task} - a registered reason only: a bounded task that ends with the stream or session it
 *       serves. The machine checks that a note exists, not that the loop terminates.
 *   <li>{@code gap:} - no release witness yet. The rows are printed as the next slice's work list, and the
 *       ceiling keeps a new gap from hiding among old ones (the first run printed two; a follow-up closed both).
 * </ul>
 *
 * <p>Boundaries, written down rather than skipped:
 *
 * <ul>
 *   <li>{@code HttpClient} is not a site: it owns no handle the caller can close on JDK 21, and its selector
 *       thread is the JDK's. {@code SshClient}/{@code SftpClient} are sites because their sessions are the
 *       connections that can leak.
 *   <li>The keyring lives in rows and bytes, not in a handle; its retirement is proven by the rotation
 *       tests and the {@code VersionCounts} reads, not by this scan.
 *   <li>The service supervisor's OS resource is the child process, counted here at {@code ServiceLaunchers}
 *       (one site, owned by {@code AgentServiceWorker}); its state machine is the service suite's subject.
 *   <li>SVN is a CLI here, so its child processes are counted with {@code ProcessBuilder}; there is no SVN
 *       client object to register.
 * </ul>
 */
class ResourceLifecycleInventoryTest {

    /** Modules with main sources on the tree this rule landed on: 11. A scan this small is the wrong scan. */
    private static final int MODULE_FLOOR = 10;

    /** Main Java files on the tree this rule landed on: 945. */
    private static final int FILE_FLOOR = 900;

    /** {@code file x kind} keys on the tree this rule landed on: 47. */
    private static final int KEY_FLOOR = 40;

    /** Acquisition hits on the tree this rule landed on: 83. */
    private static final int SITE_FLOOR = 80;

    /**
     * How many rows may say "no release witness yet". The first run measured two; a follow-up gave both executors a close
     * path, so the list is empty and the ceiling is zero - a new gap reds instead of hiding among old ones.
     */
    private static final int GAP_CEILING = 0;

    private static final Map<String, Pattern> GRAMMAR = grammar();

    private static Map<String, Pattern> grammar() {
        Map<String, Pattern> out = new LinkedHashMap<>();
        out.put(
                "thread",
                Pattern.compile("Executors\\.new[A-Za-z]+\\(|new ThreadPoolExecutor\\(|new ForkJoinPool\\(|"
                        + "Thread\\.ofVirtual\\(|Thread\\.ofPlatform\\(|new Thread\\("));
        out.put(
                "socket",
                Pattern.compile("new Socket\\(|new ServerSocket\\(|SocketChannel\\.open\\(|new DatagramSocket\\(|"
                        + "HttpServer\\.create\\(|SshClient\\.setUpDefaultClient\\(|SftpClientFactory\\.instance\\("));
        out.put("process", Pattern.compile("new ProcessBuilder\\(|Runtime\\.getRuntime\\(\\)\\.exec\\("));
        out.put("temp", Pattern.compile("Files\\.createTempFile\\(|Files\\.createTempDirectory\\("));
        out.put(
                "stream",
                Pattern.compile("private (final )?(Buffered)?(InputStream|OutputStream|Reader|Writer)(?!\\w)"));
        out.put("db", Pattern.compile("\\.getConnection\\(\\)"));
        out.put("docker", Pattern.compile("DockerClientImpl\\.getInstance\\("));
        out.put("lease", Pattern.compile("\\.claim\\("));
        return Map.copyOf(out);
    }

    private record Hit(String kind, String file, int line, String shape) {}

    private record Row(String kind, String file, List<String> shapes, String release, String note) {
        String key() {
            return kind + "\t" + file;
        }
    }

    private record Tree(Map<String, String> sources, int modules) {}

    @Test
    void everyAcquisitionInTheTreeIsRegistered() {
        Tree tree = mainTree();
        Map<String, List<Hit>> scan = scan(tree.sources());
        List<Row> rows = registry();
        Map<String, List<String>> claimed = claimedShapes(rows);
        List<String> unregistered = new ArrayList<>();
        for (String key : scan.keySet()) {
            if (!claimed.containsKey(key)) {
                for (Hit hit : scan.get(key)) {
                    unregistered.add(hit.file() + ":" + hit.line() + " " + hit.kind() + " " + hit.shape());
                }
            }
        }
        assertTrue(
                unregistered.isEmpty(),
                "these acquisitions are in the tree but no row of lifecycle-sites.tsv says what releases them;"
                        + " add a row with its release witness (or a gap row naming the closure work): "
                        + unregistered);
    }

    @Test
    void everyRegisteredRowStillDescribesTheTree() {
        Tree tree = mainTree();
        Map<String, List<Hit>> scan = scan(tree.sources());
        Map<String, List<String>> claimed = claimedShapes(registry());
        List<String> drift = new ArrayList<>();
        for (String key : claimed.keySet()) {
            List<String> actual = shapes(scan.getOrDefault(key, List.of()));
            List<String> written = claimed.get(key);
            if (!actual.equals(written)) {
                drift.add(key.replace('\t', ' ') + " registered " + written + " but the tree has " + actual);
            }
        }
        for (Row row : registry()) {
            if (!Files.isRegularFile(repoRoot().resolve(row.file()))) {
                drift.add(row.file() + " is registered but does not exist");
            }
        }
        assertTrue(
                drift.isEmpty(),
                "lifecycle-sites.tsv no longer describes the tree it was written against (counts and shapes"
                        + " both count, so a swapped expression is drift too): " + drift);
    }

    @Test
    void everyReleaseWitnessResolves() {
        Tree tree = mainTree();
        Map<String, List<Hit>> scan = scan(tree.sources());
        List<String> broken = new ArrayList<>();
        for (Row row : registry()) {
            if (row.shapes().isEmpty()) {
                broken.add(row.key() + " claims no shape");
                continue;
            }
            if (row.note().strip().length() < 20) {
                broken.add(row.key() + " has no note saying why the release is enough");
            }
            String release = row.release();
            if (release.equals("try")) {
                assertTryBound(row, scan, tree.sources(), broken);
            } else if (release.equals("task")) {
                if (row.note().strip().length() < 40) {
                    broken.add(row.key() + " is a task with no sentence about what ends it");
                }
            } else if (release.startsWith("gap:")) {
                if (release.substring("gap:".length()).strip().length() < 30) {
                    broken.add(row.key() + " is a gap with no reason");
                }
            } else if (release.contains(":")) {
                String kind = release.substring(0, release.indexOf(':'));
                String anchor = release.substring(release.indexOf(':') + 1);
                if (!List.of("close", "move", "owned", "ttl", "detached").contains(kind)) {
                    broken.add(row.key() + " has unknown release kind " + kind);
                } else if (anchor.isBlank()) {
                    broken.add(row.key() + " names release kind " + kind + " with no anchor");
                } else if (!strip(tree.sources().get(row.file())).contains(anchor)) {
                    broken.add(row.key() + " points at release anchor " + anchor + ", which is not in the file");
                }
            } else {
                broken.add(row.key() + " has unknown release " + release);
            }
        }
        assertTrue(broken.isEmpty(), "a lifecycle row claims a release witness that does not hold: " + broken);
    }

    @Test
    void theGapListIsPrintedAndDoesNotGrow() {
        List<Row> gaps = registry().stream()
                .filter(row -> row.release().startsWith("gap:"))
                .toList();
        for (Row gap : gaps) {
            System.out.println("[lifecycle-gap] " + gap.file() + " " + gap.kind() + " - "
                    + gap.release().substring("gap:".length()));
        }
        assertTrue(
                gaps.size() <= GAP_CEILING,
                "a new acquisition with no release witness was registered as a gap (" + gaps.size() + " > "
                        + GAP_CEILING + "). Fix the release instead of widening the gap list: "
                        + gaps.stream()
                                .map(gap -> gap.file() + " " + gap.kind())
                                .toList());
    }

    @Test
    void theScanReachesTheWholeTree() {
        Tree tree = mainTree();
        Map<String, List<Hit>> scan = scan(tree.sources());
        List<Row> rows = registry();
        long sites = scan.values().stream().mapToLong(List::size).sum();
        long gaps = rows.stream().filter(r -> r.release().startsWith("gap:")).count();
        System.out.println("[lifecycle] modules=" + tree.modules() + " files="
                + tree.sources().size() + " keys=" + scan.size() + " sites=" + sites + " rows=" + rows.size() + " gaps="
                + gaps);
        assertTrue(
                tree.modules() >= MODULE_FLOOR,
                "only " + tree.modules() + " modules with main sources were reached, below the floor of " + MODULE_FLOOR
                        + ": the walk, not the tree, is wrong");
        assertTrue(
                tree.sources().size() >= FILE_FLOOR,
                "only " + tree.sources().size() + " main Java files were read, below the floor of " + FILE_FLOOR
                        + ": a scan this small would report an empty tree as clean");
        assertTrue(
                scan.size() >= KEY_FLOOR,
                "only " + scan.size() + " file-by-kind keys were found, below the floor of " + KEY_FLOOR
                        + ": the grammar is not reaching the tree");
        assertTrue(
                sites >= SITE_FLOOR,
                "only " + sites + " acquisitions were found, below the floor of " + SITE_FLOOR
                        + ": a registry that matches this scan proves nothing");
    }

    @Test
    void theGrammarSeesEachShapeItRegisters() {
        Map<String, String> samples = new LinkedHashMap<>();
        samples.put("thread", "var pool = Executors.newFixedThreadPool(2);");
        samples.put("thread", "Thread thread = new Thread(runnable, \"worker\");");
        samples.put("thread", "Thread.ofVirtual().name(\"v\").start(task);");
        samples.put("socket", "Socket socket = new Socket();");
        samples.put("socket", "HttpServer server = HttpServer.create(address, 0);");
        samples.put("socket", "SshClient client = SshClient.setUpDefaultClient();");
        samples.put("process", "ProcessBuilder builder = new ProcessBuilder(\"sh\", \"-c\", command);");
        samples.put("process", "Runtime.getRuntime().exec(command);");
        samples.put("temp", "Path path = Files.createTempFile(directory, \"stage-\", \".tmp\");");
        samples.put("stream", "private OutputStream out;");
        samples.put("db", "try (Connection connection = dataSource.getConnection()) {");
        samples.put("docker", "DockerClient client = DockerClientImpl.getInstance(config, http);");
        samples.put("lease", "if (!leases.claim(tenant, instance, now, deadline)) {");
        List<String> missed = new ArrayList<>();
        for (Map.Entry<String, String> sample : samples.entrySet()) {
            Map<String, List<Hit>> scan = scan(Map.of("sample/Shape.java", sample.getValue()));
            List<Hit> hits = scan.values().stream().flatMap(List::stream).toList();
            if (hits.size() != 1 || !hits.getFirst().kind().equals(sample.getKey())) {
                missed.add(sample.getKey() + " sample produced " + hits);
            }
        }
        assertTrue(missed.isEmpty(), "the grammar stopped seeing a shape the registry names: " + missed);
    }

    @Test
    void acquisitionsInCommentsAndLiteralsAreNotSites() {
        String source = String.join(
                "\n",
                "class Shape {",
                "  // a second executor would be Executors.newFixedThreadPool(2) here",
                "  /* new ProcessBuilder(\"sh\") was removed */",
                "  String message = \"new Thread(runnable)\";",
                "  String block = \"\"\"",
                "      Files.createTempFile(directory, \"stage-\", \".tmp\")",
                "      \"\"\";",
                "  char quote = '\\'';",
                "}");
        Map<String, List<Hit>> scan = scan(Map.of("sample/Shape.java", source));
        assertTrue(scan.isEmpty(), "a commented-out or quoted acquisition was read as a site: " + scan);
    }

    @Test
    void shapesThatOnlyLookLikeAcquisitionsStayOut() {
        List<String> friendly = List.of(
                "Files.newInputStream(path);",
                "Files.newOutputStream(path);",
                "ThreadLocal<String> local = new ThreadLocal<>();",
                "ProcessHandle handle = ProcessHandle.current();",
                "HttpClient client = HttpClient.newHttpClient();",
                "connection.getConnections();",
                "triggers.claimAll();",
                "ExecutorService pool = executor;");
        List<String> wrong = new ArrayList<>();
        for (String line : friendly) {
            Map<String, List<Hit>> scan = scan(Map.of("sample/Shape.java", line));
            if (!scan.isEmpty()) {
                wrong.add(line + " was read as "
                        + scan.values().stream().flatMap(List::stream).toList());
            }
        }
        assertTrue(wrong.isEmpty(), "the grammar is wider than the acquisitions it names: " + wrong);
    }

    /**
     * The claimed hits, in file order, must each sit in a try-with-resources header. A shape can repeat in a
     * file, so the claimed sequence is consumed against the scanned sequence rather than searched by text.
     */
    private static void assertTryBound(
            Row row, Map<String, List<Hit>> scan, Map<String, String> sources, List<String> broken) {
        List<Hit> hits = scan.getOrDefault(row.key(), List.of());
        List<String> lines = strip(sources.getOrDefault(row.file(), "")).lines().toList();
        int cursor = 0;
        for (String shape : row.shapes()) {
            while (cursor < hits.size() && !hits.get(cursor).shape().equals(shape)) {
                cursor++;
            }
            if (cursor >= hits.size()) {
                broken.add(row.key() + " claims a try-with-resources " + shape + " that the scan did not find");
                continue;
            }
            Hit hit = hits.get(cursor++);
            String line = lines.get(hit.line() - 1);
            String previous = hit.line() > 1 ? lines.get(hit.line() - 2) : "";
            if (!line.contains("try (") && !previous.contains("try (")) {
                broken.add(row.key() + " line " + hit.line() + " is claimed as try-with-resources but its open"
                        + " is not in a try header: " + line.strip());
            }
        }
    }

    private static Map<String, List<String>> claimedShapes(List<Row> rows) {
        Map<String, List<String>> out = new TreeMap<>();
        for (Row row : rows) {
            out.computeIfAbsent(row.key(), _ -> new ArrayList<>()).addAll(row.shapes());
        }
        for (Map.Entry<String, List<String>> entry : out.entrySet()) {
            entry.setValue(entry.getValue().stream().sorted().toList());
        }
        return out;
    }

    private static List<String> shapes(List<Hit> hits) {
        return hits.stream().map(Hit::shape).sorted().toList();
    }

    /**
     * The registry as written. Tab separated, five columns, both directions of the claim live here: the rows
     * say what the tree has, and the scan above says whether they are still right.
     */
    private static List<Row> registry() {
        Path file = repoRoot().resolve("next-archtests").resolve("lifecycle-sites.tsv");
        List<String> lines;
        try {
            lines = Files.readAllLines(file, UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("the lifecycle registry is not readable: " + file, e);
        }
        List<Row> rows = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            if (cells.length != 5) {
                problems.add("line " + (i + 1) + " has " + cells.length + " columns, not 5");
                continue;
            }
            List<String> shapes = List.of(cells[2].split("\\|", -1));
            rows.add(new Row(cells[0], cells[1], shapes, cells[3], cells[4]));
        }
        assertTrue(problems.isEmpty(), "lifecycle-sites.tsv is malformed: " + problems);
        assertTrue(rows.size() > 0, "the lifecycle registry is empty: " + file);
        return rows;
    }

    /**
     * Every main-source Java file under every {@code next-*} module, and how many modules answered. The
     * profile-only module has no sources today and is still walked, so it cannot start having any quietly.
     */
    private static Tree mainTree() {
        Path root = repoRoot();
        Map<String, String> sources = new TreeMap<>();
        int modules = 0;
        List<Path> dirs;
        try (Stream<Path> list = Files.list(root)) {
            dirs = list.filter(path -> path.getFileName().toString().startsWith("next-"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list the modules under " + root, e);
        }
        for (Path module : dirs) {
            Path sourceRoot = module.resolve("src/main/java");
            if (!Files.isDirectory(sourceRoot)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(sourceRoot)) {
                files = walk.filter(path -> path.toString().endsWith(".java"))
                        .sorted()
                        .toList();
            } catch (IOException e) {
                throw new UncheckedIOException("cannot walk " + sourceRoot, e);
            }
            if (files.isEmpty()) {
                continue;
            }
            modules++;
            for (Path file : files) {
                try {
                    sources.put(
                            root.relativize(file)
                                    .toString()
                                    .replace(root.getFileSystem().getSeparator(), "/"),
                            Files.readString(file, UTF_8));
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot read " + file, e);
                }
            }
        }
        return new Tree(sources, modules);
    }

    /**
     * The one scanner, shared by the corpus walk and the synthetic samples so there is no second reading of
     * the grammar to drift. Comments and literals are blanked first: an acquisition quoted in a javadoc or a
     * message is prose about code, not a place that acquires anything.
     */
    private static Map<String, List<Hit>> scan(Map<String, String> sources) {
        Map<String, List<Hit>> out = new TreeMap<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            List<String> lines = strip(source.getValue()).lines().toList();
            for (int number = 0; number < lines.size(); number++) {
                String line = lines.get(number);
                for (Map.Entry<String, Pattern> entry : GRAMMAR.entrySet()) {
                    Matcher matcher = entry.getValue().matcher(line);
                    while (matcher.find()) {
                        out.computeIfAbsent(entry.getKey() + "\t" + source.getKey(), _ -> new ArrayList<>())
                                .add(new Hit(entry.getKey(), source.getKey(), number + 1, matcher.group()));
                    }
                }
            }
        }
        return out;
    }

    /**
     * Blanks comments, string literals, text blocks and character literals, preserving every newline so line
     * numbers still mean what they meant. Offsets are not preserved, but nothing here uses column numbers.
     */
    static String strip(String source) {
        char[] out = source.toCharArray();
        int i = 0;
        while (i < out.length) {
            char c = out[i];
            if (c == '/' && i + 1 < out.length && out[i + 1] == '/') {
                while (i < out.length && out[i] != '\n') {
                    out[i++] = ' ';
                }
            } else if (c == '/' && i + 1 < out.length && out[i + 1] == '*') {
                while (i < out.length && !(out[i] == '*' && i + 1 < out.length && out[i + 1] == '/')) {
                    if (out[i] != '\n') {
                        out[i] = ' ';
                    }
                    i++;
                }
                if (i < out.length) {
                    out[i++] = ' ';
                    out[i++] = ' ';
                }
            } else if (c == '"' && i + 2 < out.length && out[i + 1] == '"' && out[i + 2] == '"') {
                i = blankUntil(out, i + 3, "\"\"\"");
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out[i++] = ' ';
                while (i < out.length && out[i] != quote) {
                    if (out[i] == '\\' && i + 1 < out.length) {
                        out[i++] = ' ';
                        out[i++] = ' ';
                        continue;
                    }
                    if (out[i] != '\n') {
                        out[i] = ' ';
                    }
                    i++;
                }
                if (i < out.length) {
                    out[i++] = ' ';
                }
            } else {
                i++;
            }
        }
        return new String(out);
    }

    private static int blankUntil(char[] text, int from, String terminator) {
        int i = from;
        while (i < text.length
                && !new String(text, i, Math.min(terminator.length(), text.length - i)).equals(terminator)) {
            if (text[i] != '\n') {
                text[i] = ' ';
            }
            i++;
        }
        for (int end = Math.min(text.length, i + terminator.length()); i < end; i++) {
            text[i] = ' ';
        }
        return i;
    }

    /**
     * A full gate runs this from the repository root, an isolated run from the archtests module itself, and
     * both must find the same tree and the same registry.
     */
    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        return here;
    }
}
