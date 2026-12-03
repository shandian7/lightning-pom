package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The time source is injected, not called: {@link java.time.Clock} is a bean (TimeConfiguration) and main
 * code takes it through the constructor, because a controller that answers "when" from {@code Instant.now()}
 * cannot be asked "what did you record at that moment" in a test.
 *
 * <p>T326 delivered the control plane whole - its main sources carry zero direct calls, and the gate holds
 * that line strictly. The other modules keep a ratchet: today's count is their ceiling, every ceiling may
 * only shrink, and reaching zero is how a module leaves the table. The survey that sized these ceilings
 * counted 271 direct calls in main sources on 2026-11-22 (the risk report's 686 includes test sources,
 * which are deliberately out of scope here - tests may freeze their own time however they like).
 *
 * <p>The floors exist for the scanner, not the code: if the walk stops finding calls it once found, the
 * instrument has broken, and the message says so rather than congratulating a silent tree.
 */
class TimeSourceInventoryTest {

    /** Per-module ceilings for main sources, sized 2026-11-22 (T326 survey, call occurrences not lines). */
    private static final Map<String, Integer> CEILINGS = Map.of(
            "next-core", 11,
            "next-session", 1,
            "next-agent", 8,
            "next-runner", 15,
            "next-control-plane-adapters", 38,
            "next-infra-jdbc", 1);

    /** The module T326 swept whole; a single direct call here is a regression. */
    private static final String SWEPT_MODULE = "next-control-plane";

    /**
     * Scanner sanity: the modules above carried 74 calls after next-core's ceiling shrank from 18 to 11 on
     * 2026-12-03, when {@code StartCommandRunUseCase} moved its background timestamps onto an injected clock.
     */
    private static final int TOTAL_FLOOR = 73;

    @Test
    void mainCodeTakesItsTimeFromTheClockNotFromInstantNow() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (String module : Stream.concat(Stream.of(SWEPT_MODULE), CEILINGS.keySet().stream())
                .sorted()
                .toList()) {
            int counted = countCalls(repoRoot().resolve(module).resolve("src/main"));
            counts.put(module, counted);
            total += counted;
        }

        assertTrue(
                total >= TOTAL_FLOOR,
                "only " + total + " direct Instant.now() calls were found across main sources, below the" + " floor of "
                        + TOTAL_FLOOR + " - the walk or the counting has broken, not the code");

        for (Map.Entry<String, Integer> ceiling : CEILINGS.entrySet()) {
            int counted = counts.get(ceiling.getKey());
            assertTrue(
                    counted <= ceiling.getValue(),
                    counted + " direct Instant.now() calls in " + ceiling.getKey()
                            + "/src/main, above the ceiling of " + ceiling.getValue()
                            + " - take the time through a Clock parameter or a constructor-injected Clock bean"
                            + " instead, or lower the ceiling here with the ledger citation for the shrink");
        }

        int swept = counts.get(SWEPT_MODULE);
        assertTrue(
                swept == 0,
                swept + " direct Instant.now() calls remain in " + SWEPT_MODULE
                        + "/src/main - T326 delivered this module whole, so every one of these is a regression:"
                        + " take the time from the constructor-injected Clock bean (TimeConfiguration) instead");

        System.out.println("[T326-clock] total=" + total + " " + counts);
    }

    private static int countCalls(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        int count = 0;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList()) {
                String source = stripComments(Files.readString(file));
                int index = 0;
                while ((index = source.indexOf("Instant.now()", index)) >= 0) {
                    count++;
                    index += "Instant.now()".length();
                }
            }
        }
        return count;
    }

    private static String stripComments(String source) {
        StringBuilder stripped = new StringBuilder(source.length());
        for (String line : source.split("\\R", -1)) {
            String trimmed = line.strip();
            if (trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
                stripped.append('\n');
                continue;
            }
            int comment = line.indexOf("//");
            stripped.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        return stripped.toString();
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
}
