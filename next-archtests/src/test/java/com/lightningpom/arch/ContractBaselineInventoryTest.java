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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.MenuItem;
import com.lightningpom.protocol.MsgType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The contract surface as one digest, so that changing it is an event rather than an accident.
 *
 * <p>The individual inventories each answer one question: are the routes counted right, is every frame
 * read by both ends, does every menu point at a real action. None of them answer the question a reviewer
 * of a pull request needs: <em>what changed across the whole published surface since the last time we
 * looked?</em> This baseline is that answer. It lists the seven families that make up the contract -
 * routes, frames, actions, menus, migrations, live tables, audit verbs - one line per entry, sorted, and
 * keeps a SHA-256 of the file next to it.
 *
 * <p>Two-sided, like the lifecycle registry: an entry added in code without a baseline line reds, and a
 * baseline line that no longer exists in the tree reds too. When the change is intended, run
 * {@code tools/contract-baseline.sh} (it rewrites both files through this test's write mode) and then
 * <b>append</b> a line carrying the new digest to the {@code 破坏性变更} section of {@code docs/API.md}
 * and its English mirror. That section is checked below: the newest digest there must be the digest of
 * the file, so a baseline cannot move without a sentence saying it moved.
 *
 * <p>Where each family is read from, and why:
 *
 * <ul>
 *   <li>routes - {@code ui/src/api/api-contract.generated.ts}, which is itself generated from the
 *       controllers and freshness-gated by {@code UiContractFreshnessTest}. Reading the generated file
 *       rather than the controllers means the two gates cannot disagree about what a route is.
 *   <li>frames - {@code MsgType}, at runtime: the enum is the whole wire vocabulary, and its codes are
 *       the published numbers.
 *   <li>actions and menus - {@code Action} and {@code MenuCatalog}, at runtime, so the baseline holds the
 *       same objects the authorizer and the bootstrap hold.
 *   <li>migrations and tables - the MySQL migration files and their {@code CREATE TABLE} names. MySQL is
 *       the dialect that rebuilds a table in place, so its {@code CREATE TABLE} set is the live schema;
 *       the SQLite files carry the same versions but rebuild by copy-and-rename, which would make
 *       {@code DROP TABLE} look like a retirement when the name comes back a statement later.
 *   <li>verbs - the vocabulary list the audit inventory already maintains, read from its source rather
 *       than copied here, so there is one list and not two.
 * </ul>
 */
class ContractBaselineInventoryTest {

    /**
     * When set, the test writes the baseline and the digest instead of judging them, and the two checks
     * that read the docs step aside so the update script can run before the sentence is written.
     */
    private static final String WRITE_PROPERTY = "lightningpom.contract.write";

    private static final String BASELINE_NAME = "contract-baseline.tsv";

    private static final String DIGEST_NAME = "contract-baseline.sha256";

    /** Measured on the tree this gate landed on; each floor names a broken scan, not today's count. */
    private static final int ROUTE_FLOOR = 200;

    private static final int FRAME_FLOOR = 80;
    private static final int ACTION_FLOOR = 40;
    private static final int MENU_FLOOR = 25;
    private static final int MIGRATION_FLOOR = 100;
    private static final int TABLE_FLOOR = 60;
    private static final int VERB_FLOOR = 120;

    private static final String HEADER = String.join(
            "\n",
            "# contract: the published contract surface, one sorted line per entry. Generated by",
            "# ContractBaselineInventoryTest; regenerate with tools/contract-baseline.sh, then append a",
            "# line carrying the new digest to the 破坏性变更 section of docs/API.md and docs/API.en.md.",
            "# surface \t key \t detail",
            "");

    @Test
    void theBaselineIsTheContractSurface() {
        List<String> current = surface();
        Path file = baselinePath();
        if (writeMode()) {
            write(file, render(current));
            write(digestPath(), digestLine(digestOf(render(current))));
            System.out.println("[baseline] wrote " + current.size() + " lines digest=" + digestOf(render(current)));
            return;
        }
        List<String> recorded = recorded(file);
        List<String> missing = new ArrayList<>(current);
        missing.removeAll(recorded);
        List<String> stale = new ArrayList<>(recorded);
        stale.removeAll(current);
        assertTrue(
                missing.isEmpty() && stale.isEmpty(),
                "the contract surface moved: " + missing.size() + " entries are not in the baseline and "
                        + stale.size() + " baseline entries are gone. Run tools/contract-baseline.sh, then append a"
                        + " line with the new digest to the 破坏性变更 section. missing=" + missing + " stale=" + stale);
    }

    @Test
    void theDigestFileDescribesTheBaseline() {
        if (writeMode()) {
            System.out.println("[baseline] write mode: digest file rewritten, docs step skipped");
            return;
        }
        String actual = digestOf(read(baselinePath()));
        String recorded = read(digestPath()).strip().split("\\s+")[0];
        assertEquals(
                actual,
                recorded,
                "contract-baseline.sha256 does not describe contract-baseline.tsv; run tools/contract-baseline.sh");
    }

    @Test
    void theBreakingChangeSectionCarriesTheCurrentDigest() {
        if (writeMode()) {
            System.out.println("[baseline] write mode: append sha256:" + digestOf(render(surface())));
            return;
        }
        String digest = digestOf(read(baselinePath()));
        String cjk = section(repoRoot().resolve("docs/API.md"), "## 破坏性变更");
        String english = section(repoRoot().resolve("docs/API.en.md"), "## Breaking changes");
        assertTrue(
                cjk.contains("sha256:" + digest),
                "docs/API.md's 破坏性变更 section does not carry sha256:" + digest
                        + " - the baseline moved without a sentence saying what moved");
        assertTrue(
                english.contains("sha256:" + digest),
                "docs/API.en.md's Breaking changes section does not carry sha256:" + digest
                        + " - the two contract books must name the same baseline");
    }

    @Test
    void theDocumentedCountsAreTheContract() {
        String card = read(repoRoot().resolve("docs/QUALITY-BASELINE.md"));
        int tenant = first(card, "tenant actions (\\d+) / platform actions (\\d+)", 1);
        int platform = first(card, "tenant actions (\\d+) / platform actions (\\d+)", 2);
        int buttons = first(card, "menu buttons (\\d+)", 1);
        int tables = first(card, "tables \\*\\*(\\d+)\\*\\*", 1);
        int verbs = first(card, "audit verbs \\*\\*(\\d+)\\*\\*", 1);
        assertEquals(
                Action.tenantOnly().size(),
                tenant,
                "the quality baseline's tenant-action count is not the enum's tenantOnly() size");
        assertEquals(
                Action.platformOnly().size(),
                platform,
                "the quality baseline's platform-action count is not the enum's platformOnly() size");
        assertEquals(
                MenuCatalog.all().stream()
                        .filter(menu -> menu.kind().name().equals("BUTTON"))
                        .count(),
                buttons,
                "the quality baseline's menu-button count is not the catalog's BUTTON count");
        assertEquals(
                liveTables().size(), tables, "the quality baseline's table count is not the migrations' live tables");
        assertEquals(
                verbs(linesOf(vocabularySource())).size(),
                verbs,
                "the quality baseline's verb count is not the vocabulary's size");
    }

    /**
     * The Java catalog is the source the bootstrap copies, and the migrations seed the same rows. A seed
     * that drifts from the catalog means a fresh installation and a bootstrapped one see different menus -
     * the shape the menu item record was added to prevent.
     */
    @Test
    void theMenuCatalogIsWhatTheMigrationsSeed() {
        Map<String, Seeded> seeded = menuSeeds();
        List<MenuItem> catalog = MenuCatalog.all();
        List<String> drift = new ArrayList<>();
        for (MenuItem item : catalog) {
            Seeded seed = seeded.remove(item.code());
            if (seed == null) {
                drift.add(item.code() + " is in the catalog but no migration seeds it");
                continue;
            }
            String action = item.action() == null ? null : item.action().name();
            if (!seed.kind().equals(item.kind().name())
                    || !Objects.equals(seed.parent(), item.parentCode())
                    || !Objects.equals(seed.route(), item.route())
                    || !seed.titleKey().equals(item.titleKey())
                    || !Objects.equals(seed.action(), action)
                    || seed.orderNo() != item.orderNo()) {
                drift.add(item.code() + " seeded as " + seed + " but the catalog says " + item);
            }
        }
        drift.addAll(seeded.keySet().stream()
                .map(code -> code + " is seeded but not in the catalog")
                .toList());
        assertTrue(drift.isEmpty(), "the menu catalog and the migration seeds disagree: " + drift);
    }

    @Test
    void theScanReachesEverySurface() {
        List<String> lines = surface();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String line : lines) {
            counts.merge(line.substring(0, line.indexOf('\t')), 1, Integer::sum);
        }
        System.out.println(
                "[baseline] surfaces=" + counts + " lines=" + lines.size() + " digest=" + digestOf(render(lines)));
        assertTrue(
                counts.getOrDefault("route", 0) >= ROUTE_FLOOR,
                "only " + counts.get("route") + " routes were read, below the floor of " + ROUTE_FLOOR);
        assertTrue(
                counts.getOrDefault("frame", 0) >= FRAME_FLOOR,
                "only " + counts.get("frame") + " frames were read, below the floor of " + FRAME_FLOOR);
        assertTrue(
                counts.getOrDefault("action", 0) >= ACTION_FLOOR,
                "only " + counts.get("action") + " actions were read, below the floor of " + ACTION_FLOOR);
        assertTrue(
                counts.getOrDefault("menu", 0) >= MENU_FLOOR,
                "only " + counts.get("menu") + " menus were read, below the floor of " + MENU_FLOOR);
        assertTrue(
                counts.getOrDefault("migration", 0) >= MIGRATION_FLOOR,
                "only " + counts.get("migration") + " migrations were read, below the floor of " + MIGRATION_FLOOR);
        assertTrue(
                counts.getOrDefault("table", 0) >= TABLE_FLOOR,
                "only " + counts.get("table") + " live tables were read, below the floor of " + TABLE_FLOOR);
        assertTrue(
                counts.getOrDefault("verb", 0) >= VERB_FLOOR,
                "only " + counts.get("verb") + " verbs were read, below the floor of " + VERB_FLOOR);
    }

    /** One sorted line per contract entry: {@code surface TAB key TAB detail}. */
    private static List<String> surface() {
        List<String> lines = new ArrayList<>();
        for (String route : matches(
                read(repoRoot().resolve("ui/src/api/api-contract.generated.ts")),
                "'((?:GET|POST|PUT|DELETE|PATCH) /[^']*)'")) {
            lines.add("route\t" + route + "\t");
        }
        for (MsgType type : MsgType.values()) {
            lines.add("frame\t" + type.name() + "\t" + type.code());
        }
        Set<Action> platform = Action.platformOnly();
        for (Action action : Action.values()) {
            lines.add("action\t" + action.name() + "\t" + (platform.contains(action) ? "platform" : "tenant"));
        }
        for (MenuItem menu : MenuCatalog.all()) {
            lines.add("menu\t" + menu.code() + "\t" + menu.kind().name());
        }
        for (String migration : migrations()) {
            lines.add("migration\t" + migration.substring(0, migration.indexOf("__")) + "\t"
                    + migration.substring(migration.indexOf("__") + 2, migration.length() - ".sql".length()));
        }
        for (String table : liveTables()) {
            lines.add("table\t" + table + "\t");
        }
        for (String verb : verbs(linesOf(vocabularySource()))) {
            lines.add("verb\t" + verb + "\t");
        }
        lines.sort(null);
        return lines;
    }

    private static List<String> migrations() {
        Path dir = repoRoot().resolve("next-platform-starter/src/main/resources/db/migration/mysql");
        try (Stream<Path> list = Files.list(dir)) {
            return list.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("V") && name.endsWith(".sql"))
                    .sorted((left, right) -> Integer.compare(version(left), version(right)))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list the migrations in " + dir, e);
        }
    }

    private static int version(String sqlFile) {
        return Integer.parseInt(sqlFile.substring(1, sqlFile.indexOf("__")));
    }

    /** The live tables: MySQL creates each one once; its rebuilds are in place, not copy-and-rename. */
    private static Set<String> liveTables() {
        Set<String> tables = new TreeSet<>();
        Set<String> ordered = new LinkedHashSet<>();
        for (String migration : migrations()) {
            String sql = read(repoRoot()
                    .resolve("next-platform-starter/src/main/resources/db/migration/mysql")
                    .resolve(migration));
            ordered.addAll(matches(sql, "CREATE TABLE (\\w+) \\("));
            // MySQL rebuilds a table in place, so a DROP TABLE here is a real retirement, not the
            // copy-and-rename SQLite uses. A retired table must leave the live schema and the baseline.
            ordered.removeAll(matches(sql, "DROP TABLE(?: IF EXISTS)? (\\w+)"));
        }
        tables.addAll(ordered);
        return tables;
    }

    /** Each seeded menu row, read from every migration that inserts into the table. */
    private static Map<String, Seeded> menuSeeds() {
        // One alternation, scanned in document order: V104 deletes a code and then re-inserts it with a new
        // parent, so doing all inserts before all deletes would lose the row.
        Pattern statement = Pattern.compile(
                "\\('([^']+)', '(PAGE|BUTTON)', (NULL|'([^']*)'), (NULL|'([^']*)'), '([^']+)', (NULL|'([^']*)'), (\\d+)\\)"
                        + "|DELETE FROM menu_item WHERE code (?:= '([^']+)'|IN \\(([^)]*)\\))"
                        + "|UPDATE menu_item SET action_code = '([^']+)' WHERE code = '([^']+)'");
        Map<String, Seeded> seeded = new LinkedHashMap<>();
        for (String migration : migrations()) {
            String sql = read(repoRoot()
                    .resolve("next-platform-starter/src/main/resources/db/migration/sqlite")
                    .resolve(migration));
            if (!sql.contains("INSERT INTO menu_item")
                    && !sql.contains("DELETE FROM menu_item")
                    && !sql.contains("UPDATE menu_item")) {
                continue;
            }
            Matcher matcher = statement.matcher(sql);
            while (matcher.find()) {
                if (matcher.group(13) != null) {
                    // A later migration may re-point an existing button at a finer action (V138 split run,
                    // cancel and rerun out of MANAGE_PIPELINES). The row keeps its identity; only the action
                    // changes, so the seed map is updated in place.
                    Seeded previous = seeded.get(matcher.group(14));
                    if (previous != null) {
                        seeded.put(
                                matcher.group(14),
                                new Seeded(
                                        previous.kind(),
                                        previous.parent(),
                                        previous.route(),
                                        previous.titleKey(),
                                        matcher.group(13),
                                        previous.orderNo()));
                    }
                } else if (matcher.group(1) != null) {
                    seeded.put(
                            matcher.group(1),
                            new Seeded(
                                    matcher.group(2),
                                    matcher.group(4),
                                    matcher.group(6),
                                    matcher.group(7),
                                    matcher.group(9),
                                    Integer.parseInt(matcher.group(10))));
                } else {
                    // A later migration may retire a menu (V104 removed the pages the console's object split
                    // collapsed). The catalog is the live surface, so a delete counts as a seed.
                    if (matcher.group(11) != null) {
                        seeded.remove(matcher.group(11));
                    } else {
                        for (String code : matcher.group(12).split(",")) {
                            seeded.remove(code.trim().replace("'", ""));
                        }
                    }
                }
            }
        }
        return seeded;
    }

    private record Seeded(String kind, String parent, String route, String titleKey, String action, int orderNo) {}

    private static Path vocabularySource() {
        return repoRoot()
                .resolve("next-archtests/src/test/java/com/lightningpom/arch/AuditActionVocabularyInventoryTest.java");
    }

    private static List<String> verbs(List<String> source) {
        List<String> verbs = new ArrayList<>();
        String text = String.join("\n", source);
        Matcher matcher = Pattern.compile("VOCABULARY\\.put\\(\\s*\"([^\"]+)\"").matcher(text);
        while (matcher.find()) {
            verbs.add(matcher.group(1));
        }
        verbs.sort(null);
        return verbs;
    }

    /** The newest digest written in one section, and nothing after the next heading. */
    private static String section(Path file, String heading) {
        String text = read(file);
        int start = text.indexOf(heading);
        assertTrue(start >= 0, "the contract book has no section: " + heading + " in " + file);
        int end = text.indexOf("\n## ", start + heading.length());
        return end < 0 ? text.substring(start) : text.substring(start, end);
    }

    private static int first(String text, String pattern, int group) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        assertTrue(matcher.find(), "the card no longer states the count: " + pattern);
        return Integer.parseInt(matcher.group(group));
    }

    private static List<String> matches(String text, String pattern) {
        List<String> out = new ArrayList<>();
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        while (matcher.find()) {
            out.add(matcher.group(1));
        }
        return out;
    }

    private static String render(List<String> lines) {
        return HEADER + String.join("\n", lines) + "\n";
    }

    private static List<String> recorded(Path file) {
        List<String> out = new ArrayList<>();
        for (String line : linesOf(file)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                out.add(line);
            }
        }
        return out;
    }

    private static List<String> linesOf(Path file) {
        return read(file).lines().toList();
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    private static void write(Path file, String content) {
        try {
            Files.writeString(file, content, UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    private static String digestOf(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the platform", e);
        }
    }

    private static String digestLine(String digest) {
        return digest + "  " + BASELINE_NAME + "\n";
    }

    private static boolean writeMode() {
        return Boolean.getBoolean(WRITE_PROPERTY);
    }

    private static Path baselinePath() {
        return repoRoot().resolve("next-archtests").resolve(BASELINE_NAME);
    }

    private static Path digestPath() {
        return repoRoot().resolve("next-archtests").resolve(DIGEST_NAME);
    }

    /**
     * A full gate runs this from the repository root, an isolated run from the archtests module itself, and
     * both must find the same tree.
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
