package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Two deployment facts that no compiler checks: that the assembly root names every configuration class, and
 * that the shipped {@code application.yml} keeps the server-side security properties it is supposed to.
 *
 * <p>The first is a single-entry-point claim. Spring finds every {@code @Configuration} class under the
 * application's package by component scan, so a new one joins the application the moment it is annotated -
 * and the class that is supposed to be the readable list of "what is in this application" would silently stop
 * being that list. The claim is therefore about the list, not about the beans: the import is redundant to
 * Spring and load-bearing to a reader (or a delivery assertion) walking in through one door.
 *
 * <p>The second is a defaults claim. {@code forward-headers-strategy}, session timeout, cookie {@code secure}
 * and graceful shutdown are security/availability decisions that only exist as YAML defaults: a deleted key
 * does not fail the build, it changes what a fresh deployment does. Each asserted value is the deliberate
 * default, and the environment variable beside it is the production override - removing the placeholder while
 * keeping the value would look green and leave a deployment unable to change it.
 */
class DeploymentAssemblyInventoryTest {

    private static final Pattern CONFIGURATION = Pattern.compile("^@Configuration\\b", Pattern.MULTILINE);

    private static final Pattern IMPORT_BLOCK = Pattern.compile("@Import\\(\\{([^}]*)\\}\\)", Pattern.DOTALL);

    /** The deployment's default posture, each with the override that production is supposed to use. */
    private static final List<String> EXPECTED_SERVER_PROPERTIES = List.of(
            "forward-headers-strategy: ${LIGHTNINGPOM_FORWARD_HEADERS:none}",
            "shutdown: graceful",
            "timeout: ${LIGHTNINGPOM_SESSION_TIMEOUT:8h}",
            "secure: ${LIGHTNINGPOM_COOKIE_SECURE:false}");

    @Test
    void theAssemblyRootImportsEveryConfigurationClass() throws IOException {
        Path configPackage = root().resolve("next-control-plane/src/main/java/com/lightningpom/controlplane/config");
        TreeSet<String> configurations = new TreeSet<>();
        try (Stream<Path> files = Files.list(configPackage)) {
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString().replace(".java", "");
                if (!name.equals("ControlPlaneConfiguration")
                        && CONFIGURATION
                                .matcher(Files.readString(file, StandardCharsets.UTF_8))
                                .find()) {
                    configurations.add(name);
                }
            }
        }
        String assembly =
                Files.readString(configPackage.resolve("ControlPlaneConfiguration.java"), StandardCharsets.UTF_8);
        Matcher imports = IMPORT_BLOCK.matcher(assembly);
        assertTrue(
                imports.find(),
                "ControlPlaneConfiguration no longer declares an @Import({...}) block, so the"
                        + " single assembly entry point this test is about has no list to read");
        List<String> imported = new ArrayList<>();
        for (String token : imports.group(1).split(",")) {
            String name = token.trim();
            if (!name.isEmpty()) {
                imported.add(name.replace(".class", ""));
            }
        }
        TreeSet<String> importedOnce = new TreeSet<>(imported);
        assertTrue(
                configurations.size() >= 15,
                "the scan found " + configurations.size()
                        + " configuration classes, below the 16 this package holds today - the scan is broken, and an"
                        + " empty import list would then pass as complete");
        assertEquals(
                imported.size(), importedOnce.size(), "ControlPlaneConfiguration imports a class twice: " + imported);
        assertEquals(
                configurations,
                importedOnce,
                "these configuration classes are not named by the single"
                        + " assembly entry point (or it names a class that is not one): add the missing class to"
                        + " ControlPlaneConfiguration's @Import and remove stale names - component scan would still make"
                        + " it a bean, so nothing else would fail while this list stops being the answer to 'what is in"
                        + " this application'");
    }

    @Test
    void theShippedServerBlockKeepsItsSecurityDefaultsAndOverrides() throws IOException {
        String yaml = Files.readString(
                root().resolve("next-control-plane/src/main/resources/application.yml"), StandardCharsets.UTF_8);
        String server = serverBlock(yaml);
        List<String> missing = new ArrayList<>();
        for (String property : EXPECTED_SERVER_PROPERTIES) {
            if (!server.contains(property)) {
                missing.add(property);
            }
        }
        assertTrue(
                missing.isEmpty(),
                "the server block no longer ships these deployment defaults (or lost the"
                        + " environment variable that overrides them): " + missing);
    }

    /**
     * The block that starts at the top-level {@code server:} key and ends at the next column-zero key. Scoped
     * rather than searched document-wide so the same property name moving under, say, {@code logging} would be
     * a red here rather than a match.
     */
    private static String serverBlock(String yaml) {
        int start = yaml.indexOf("\nserver:");
        assertTrue(start >= 0, "application.yml has no top-level server: block any more");
        for (int i = start + 1; i < yaml.length(); i++) {
            char at = yaml.charAt(i);
            if (at == '\n' && i + 1 < yaml.length() && !Character.isWhitespace(yaml.charAt(i + 1))) {
                return yaml.substring(start, i);
            }
        }
        return yaml.substring(start);
    }

    private static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-core")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return root;
    }
}
