package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every {@code ApplicationRunner} in the control plane carries an explicit phase: an {@code @Order} naming a
 * {@code StartupPhases} constant, either on the runner class or on the {@code @Bean} method that builds it.
 * Bean definition order is not a guarantee a first boot can lean on, and the phases exist so the timeline -
 * migration, pre-web bootstrap, seeds, operational work - is written in one place instead of remembered in
 * three.
 *
 * <p>{@code BootstrapAdminRunner} is deliberately absent from this gate: it is a {@code
 * SmartInitializingSingleton}, a different mechanism with its own reason (the web server must not be able to
 * answer before the bootstrap admin exists), and its javadoc carries that argument.
 *
 * <p>The floor exists for the scanner rather than the code: four runners were ordered on the day this gate
 * was written (T329), and a walk that finds fewer has broken.
 */
class StartupPhaseInventoryTest {

    private static final int RUNNER_FLOOR = 4;

    private static final Pattern RUNNER = Pattern.compile("implements\\s+ApplicationRunner");
    private static final Pattern ORDER = Pattern.compile("@Order\\s*\\(\\s*StartupPhases\\.");

    /** A construction site, fully qualified or not: the @Bean methods here build runners by their FQN. */
    private static Pattern construction(String className) {
        return Pattern.compile("new\\s+[\\w.]*\\b" + className + "\\s*\\(");
    }

    @Test
    void everyApplicationRunnerCarriesAnExplicitPhase() throws IOException {
        Path main = repoRoot().resolve("next-control-plane/src/main/java");
        List<String> runners = new ArrayList<>();
        try (Stream<Path> files = Files.walk(main)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList()) {
                String source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                Matcher matcher = RUNNER.matcher(source);
                while (matcher.find()) {
                    runners.add(file.getFileName().toString());
                }
            }
        }
        assertTrue(
                runners.size() >= RUNNER_FLOOR,
                "only " + runners.size() + " ApplicationRunner implementations were found, below the floor of "
                        + RUNNER_FLOOR + " - the walk has broken, not the code");

        List<Path> sources = null;
        List<String> unordered = new ArrayList<>();
        List<String> phases = new ArrayList<>();
        for (String runner : runners.stream().distinct().toList()) {
            String className = runner.replace(".java", "");
            if (sources == null) {
                sources = new ArrayList<>();
                try (Stream<Path> files = Files.walk(main)) {
                    files.filter(p -> p.getFileName().toString().endsWith(".java"))
                            .forEach(sources::add);
                }
            }
            if (ordered(main.resolve("com/lightningpom/controlplane"), runner)) {
                phases.add(className);
                continue;
            }
            boolean orderedAtConstruction = false;
            Pattern built = construction(className);
            for (Path file : sources) {
                String[] lines = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\\R", -1);
                for (int i = 0; i < lines.length; i++) {
                    if (!built.matcher(lines[i]).find()) {
                        continue;
                    }
                    // The @Order must sit on the @Bean method that builds THIS runner - within a few lines
                    // above the construction. A file-level check would let one runner's annotation bless
                    // its unordered neighbour in the same configuration class, which is exactly how a
                    // mutation of one phase survived this gate's first draft.
                    boolean near = false;
                    for (int j = Math.max(0, i - 6); j < i; j++) {
                        if (ORDER.matcher(lines[j]).find()) {
                            near = true;
                            break;
                        }
                    }
                    if (near) {
                        orderedAtConstruction = true;
                        break;
                    }
                }
                if (orderedAtConstruction) {
                    break;
                }
            }
            if (orderedAtConstruction) {
                phases.add(className + " (at construction)");
            } else {
                unordered.add(className);
            }
        }

        assertTrue(
                unordered.isEmpty(),
                "ApplicationRunner implementations with no explicit phase: " + unordered
                        + " - put @Order(StartupPhases.<PHASE>) on the class or on the @Bean method that"
                        + " builds it, and add the phase to StartupPhases with its reason in the timeline"
                        + " javadoc");
        System.out.println("[T329-phases] runners=" + runners.size() + " ordered=" + phases);
    }

    private static boolean ordered(Path root, String runnerFile) throws IOException {
        Path file = find(root, runnerFile);
        if (file == null) {
            return false;
        }
        return ORDER.matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8))
                .find();
    }

    private static Path find(Path root, String name) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.getFileName().toString().equals(name))
                    .findFirst()
                    .orElse(null);
        }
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
