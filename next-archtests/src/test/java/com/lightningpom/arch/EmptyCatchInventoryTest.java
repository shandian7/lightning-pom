package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Empty catch blocks in main sources hide failures without a trace. The 2026-12-15 scan found 98; the tree
 * still carries legacy sites whose cleanup is tracked by this ratchet. New empty catches fail, and existing
 * files may only reduce their count. Best-effort cleanup goes through {@code BestEffort.close/run} instead.
 * Regenerate after removing catches with {@code -Dlightningpom.emptycatch.write=true}.
 */
class EmptyCatchInventoryTest {

    private static final String WRITE_PROPERTY = "lightningpom.emptycatch.write";

    private static final String BASELINE = "empty-catch-baseline.tsv";

    private static final Pattern EMPTY_CATCH = Pattern.compile("catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}");

    @Test
    void emptyCatchesOnlyShrink() throws IOException {
        Map<String, Integer> current = scan();
        Path file = RepoTree.root().resolve("next-archtests").resolve(BASELINE);
        if (System.getProperty(WRITE_PROPERTY) != null) {
            StringBuilder out = new StringBuilder(
                    "# Empty catch blocks in main sources measured by EmptyCatchInventoryTest. Only shrink.\n"
                            + "# count\tpath\n");
            current.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(e -> out.append(e.getValue())
                            .append('\t')
                            .append(e.getKey())
                            .append('\n'));
            Files.writeString(file, out.toString());
            return;
        }
        Map<String, Integer> recorded = read(file);
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : current.entrySet()) {
            Integer before = recorded.get(entry.getKey());
            if (before == null) {
                failures.add(entry.getKey() + " adds " + entry.getValue() + " empty catch block(s)");
            } else if (entry.getValue() > before) {
                failures.add(entry.getKey() + " grew from " + before + " to " + entry.getValue() + " empty catches");
            } else if (entry.getValue() < before) {
                failures.add(entry.getKey() + " shrank from " + before + " to " + entry.getValue()
                        + "; regenerate the baseline with -Dlightningpom.emptycatch.write=true");
            }
        }
        for (String path : recorded.keySet()) {
            if (!current.containsKey(path)) {
                failures.add(path + " no longer has empty catches; regenerate the baseline");
            }
        }
        assertTrue(failures.isEmpty(), "empty-catch ratchet failed:\n  " + String.join("\n  ", failures));
    }

    private static Map<String, Integer> scan() throws IOException {
        Path root = RepoTree.root();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Path path : MainSources.javaFiles()) {
            String source =
                    Files.readString(path).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
            int count = 0;
            Matcher matcher = EMPTY_CATCH.matcher(source);
            while (matcher.find()) {
                count++;
            }
            if (count > 0) {
                out.put(root.relativize(path).toString().replace('\\', '/'), count);
            }
        }
        return out;
    }

    private static Map<String, Integer> read(Path file) throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            out.put(parts[1], Integer.parseInt(parts[0]));
        }
        return out;
    }
}
