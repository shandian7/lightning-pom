package com.lightningpom.arch;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * PermissionContext's test-fixture setters must not enter production code (JEP 506, JDK 25).
 *
 * <p>The context binds a permission snapshot with a ScopedValue on the four production paths: the servlet
 * filter, the batch dispatcher and the two public trigger doors. A ScopedValue has no setter, which is the
 * property that keeps a snapshot from leaking onto a pooled virtual thread. The {@code set}/{@code clear}
 * pair exists only because JUnit callbacks cannot wrap a test body in a structured scope - a fixture binds in
 * {@code @BeforeEach} and unbinds in {@code @AfterEach}, which is outside the call stack that could open a
 * scope. If production code starts using that pair, the guarantee is gone: a value set in one request can be
 * read by the next one on the same thread.
 *
 * <p>This test reads source text rather than bytecode because the distinction it guards is exactly source
 * level - the two methods are ordinary static calls, and only the package tells them apart. It floors the
 * test-side hits as well, so a broken walk cannot report zero violations by finding nothing at all.
 */
class PermissionScopeInventoryTest {

    private static final String SET = "PermissionContext.set(";
    private static final String CLEAR = "PermissionContext.clear()";

    @Test
    void noProductionCodeUsesTheTestFixtureSetters() throws IOException {
        List<String> violations = new ArrayList<>();
        int fixtures = 0;
        try (Stream<Path> roots = Files.list(repoRoot())) {
            for (Path root : roots.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("next-"))
                    .sorted()
                    .toList()) {
                Path main = root.resolve("src/main");
                if (Files.isDirectory(main)) {
                    scan(main, SET, violations, null);
                    scan(main, CLEAR, violations, null);
                }
                Path test = root.resolve("src/test");
                if (Files.isDirectory(test)) {
                    int[] count = new int[1];
                    scan(test, SET, null, count);
                    scan(test, CLEAR, null, count);
                    fixtures += count[0];
                }
            }
        }
        System.out.println("[T341-perm] productionViolations=" + violations.size() + " testFixtureCalls=" + fixtures);
        assertTrue(
                violations.isEmpty(), "the ScopedValue guarantee is lost if production uses a setter: " + violations);
        assertTrue(
                fixtures >= 10,
                "only " + fixtures + " test fixture calls found - the walk is wrong, not the production code");
    }

    /** A full gate runs from the repo root; an isolated run may start in the archtests module itself. */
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

    private static void scan(Path root, String needle, List<String> violations, int[] count) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList()) {
                String text = Files.readString(file, UTF_8);
                int from = 0;
                while ((from = text.indexOf(needle, from)) >= 0) {
                    if (violations != null) {
                        violations.add(file + " has " + needle.trim());
                    }
                    if (count != null) {
                        count[0]++;
                    }
                    from += needle.length();
                }
            }
        }
    }
}
