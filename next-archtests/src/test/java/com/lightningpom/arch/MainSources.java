package com.lightningpom.arch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * The main-source tree the code-health inventories measure: every {@code next-*} module except this one, only
 * {@code src/main/java}, sorted so a baseline is stable across machines.
 *
 * <p>The record, empty-catch and source-size ratchets all walk the same tree; one walk keeps their scopes
 * identical and keeps the walk itself out of each ratchet.
 */
final class MainSources {

    private MainSources() {}

    static List<Path> javaFiles() throws IOException {
        Path root = RepoTree.root();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root)) {
            for (Path module : modules.toList()) {
                String name = module.getFileName().toString();
                if (!name.startsWith("next-") || name.equals("next-archtests")) {
                    continue;
                }
                Path sources = module.resolve("src/main/java");
                if (!Files.isDirectory(sources)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(sources)) {
                    walk.filter(path -> path.toString().endsWith(".java")).forEach(files::add);
                }
            }
        }
        files.sort(null);
        return files;
    }
}
